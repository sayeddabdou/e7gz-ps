package ps.e7gz.admin.internal.metrics;

import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.observability.ReportGauges.Ratio;

/**
 * The PRD section 4.2 metrics the two report jobs of E7-104 do not already publish (terminal reasons, attendance mix
 * and capture rate), counted from the database (arch 11 section 5.2; E7-100). Counts and shares only: nothing here
 * identifies a customer.
 *
 * <p>Unless a figure says otherwise it covers what was created, or happened, in the {@code window} that ends at
 * {@code now}.
 */
@Component
class BusinessFigures {

    /** Online requests of the window and what became of each, from the immutable history. */
    private static final String REQUESTS = """
            WITH request AS (
                SELECT b.id, b.customer_id FROM booking.booking b
                 WHERE b.source = 'ONLINE' AND b.created_at > :from AND b.created_at <= :now),
            step AS (
                SELECT h.booking_id,
                       bool_or(h.to_status = 'CONFIRMED') AS confirmed,
                       bool_or(h.to_status = 'VENUE_RESPONSE_EXPIRED') AS expired,
                       bool_or(h.to_status = 'CONFIRMED' AND h.from_status = 'AWAITING_CUSTOMER_CONFIRMATION') AS revived,
                       min(h.occurred_at) FILTER (WHERE h.to_status = 'PENDING') AS asked_at,
                       min(h.occurred_at) FILTER (WHERE h.from_status = 'PENDING' AND h.actor_type = 'VENUE'
                                                    AND h.to_status IN ('CONFIRMED', 'REJECTED')) AS answered_at
                  FROM booking.booking_history h JOIN request r ON r.id = h.booking_id
                 WHERE h.entry_kind = 'STATUS_TRANSITION'
                 GROUP BY h.booking_id)
            SELECT count(*) AS requests, count(DISTINCT r.customer_id) AS customers,
                   count(*) FILTER (WHERE s.confirmed) AS confirmed,
                   count(*) FILTER (WHERE s.expired) AS expired,
                   count(*) FILTER (WHERE s.expired AND s.revived) AS revived,
                   (percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM s.answered_at - s.asked_at))
                       FILTER (WHERE s.answered_at IS NOT NULL) * 1000)::bigint AS median_ms
              FROM request r LEFT JOIN step s ON s.booking_id = r.id""";

    private static final String SHARES = """
            SELECT (SELECT count(*) FROM booking.booking
                     WHERE created_at > :from AND created_at <= :now) AS bookings,
                   (SELECT count(*) FROM booking.booking
                     WHERE source = 'MANUAL' AND created_at > :from AND created_at <= :now) AS manual,
                   (SELECT count(*) FROM admin.admin_alert
                     WHERE kind = 'INVARIANT_VIOLATION' AND payload->>'invariant' = 'NFR_28_ACTIVE_RESERVATION_OVERLAP'
                       AND created_at > :from AND created_at <= :now) AS double_bookings,
                   (SELECT count(*) FROM audit.audit_event
                     WHERE actor_type = 'ADMIN' AND action NOT IN ('ADMIN_LOGIN_SUCCEEDED', 'ADMIN_LOGIN_FAILED')
                       AND occurred_at > :from AND occurred_at <= :now) AS interventions,
                   (SELECT count(*) FROM operations.owner_review
                     WHERE entered_at > :from AND entered_at <= :now) AS owner_reviews,
                   (SELECT count(*) FROM review.review_report WHERE resolved_at IS NULL) AS open_reports,
                   (SELECT count(*) FROM iam.account_deletion_request WHERE completed_at IS NULL) AS open_deletions""";

    /**
     * A correction is one Admin action on recorded attendance (PRD section 4.2, G4): one that writes two history rows -
     * the reversed evidence and the corrected result, at one instant - counts once.
     */
    private static final String ATTENDANCE = """
            SELECT (SELECT count(*) FROM attendance.attendance_record a JOIN booking.booking b ON b.id = a.booking_id
                     WHERE b.source = 'ONLINE' AND b.end_at > :from AND b.end_at <= :now
                       AND a.result IS NOT NULL AND a.result <> 'NOT_APPLICABLE') AS resolved,
                   (SELECT count(*) FROM attendance.attendance_record a JOIN booking.booking b ON b.id = a.booking_id
                     WHERE b.source = 'ONLINE' AND b.end_at > :from AND b.end_at <= :now
                       AND a.result = 'ABSENT_NO_SHOW') AS no_shows,
                   (SELECT count(*) FROM booking.booking_history
                     WHERE event_type IN ('CHECK_IN_RECORDED', 'LATE_PRESENT_RECORDED', 'NO_SHOW_RECORDED')
                       AND occurred_at > :from AND occurred_at <= :now) AS events,
                   (SELECT count(DISTINCT (booking_id, occurred_at)) FROM booking.booking_history
                     WHERE event_type IN ('ATTENDANCE_CORRECTED', 'NO_SHOW_REVERSED', 'CHECK_IN_REVERSED',
                                          'LATE_PRESENT_REVERSED') AND actor_type = 'ADMIN'
                       AND occurred_at > :from AND occurred_at <= :now) AS corrections""";

    /** Verified Player conversion is over every live customer account, not the window (Spec v5: 10 attended bookings). */
    private static final String ENGAGEMENT = """
            SELECT (SELECT count(*) FROM iam.user_account WHERE anonymised_at IS NULL) AS customers,
                   (SELECT count(*) FROM trust.trust_projection p JOIN iam.user_account u ON u.id = p.user_id
                     WHERE u.anonymised_at IS NULL AND p.completed_attended_count >= 10) AS reached_ten,
                   (SELECT count(*) FROM tournament.tournament
                     WHERE created_at > :from AND created_at <= :now) AS tournaments,
                   (SELECT count(*) FROM tournament.tournament t
                     WHERE t.created_at > :from AND t.created_at <= :now AND EXISTS (
                           SELECT 1 FROM tournament.tournament_history h
                            WHERE h.tournament_id = t.id AND h.to_status = 'CONFIRMED')) AS filled,
                   (SELECT count(*) FROM venue.venue WHERE marketplace_status = 'ACTIVE') AS venues,
                   (SELECT count(*) FROM venue.venue v WHERE v.marketplace_status = 'ACTIVE' AND EXISTS (
                           SELECT 1 FROM review.review r WHERE r.venue_id = v.id AND r.status = 'ACTIVE')) AS reviewed,
                   (SELECT count(*) FROM loyalty.referral
                     WHERE created_at > :from AND created_at <= :now) AS referrals,
                   (SELECT count(*) FROM loyalty.referral
                     WHERE created_at > :from AND created_at <= :now AND status = 'REWARDED') AS rewarded""";

    /**
     * Minutes booked (bookings and tournaments, up to their release) of the minutes the venue was open, for each of the
     * rooms that are ACTIVE now - a room added or disabled inside the window is counted as it stands today.
     */
    private static final String UTILISATION = """
            WITH open_time AS (
                SELECT s.venue_id, sum(extract(epoch FROM least(upper(s.session_period), :now)
                                                          - greatest(lower(s.session_period), :from)) / 60) AS minutes
                  FROM venue.operating_session s
                 WHERE s.session_period && tstzrange(:from, :now, '[)')
                 GROUP BY s.venue_id),
            room AS (
                SELECT venue_id, count(*) AS rooms FROM resource.resource
                 WHERE base_state = 'ACTIVE' GROUP BY venue_id),
            reserved AS (
                SELECT r.venue_id,
                       sum(greatest(extract(epoch FROM
                               least(rr.planned_end, coalesce(rr.actual_reservation_release_at, rr.planned_end), :now)
                               - greatest(rr.planned_start, :from)) / 60, 0)) AS minutes
                  FROM inventory.resource_reservation rr JOIN resource.resource r ON r.id = rr.resource_id
                 WHERE rr.reservation_type IN ('BOOKING', 'TOURNAMENT_HOLD')
                   AND rr.planned_range && tstzrange(:from, :now, '[)')
                 GROUP BY r.venue_id)
            SELECT o.venue_id, coalesce(d.minutes, 0)::bigint AS reserved, (o.minutes * m.rooms)::bigint AS open
              FROM open_time o JOIN room m ON m.venue_id = o.venue_id
              LEFT JOIN reserved d ON d.venue_id = o.venue_id""";

    private static final String BANS = """
            SELECT penalty_stage::text AS stage, count(*) AS bans FROM trust.ban_instance
             WHERE activated_at > :from AND activated_at <= :now GROUP BY penalty_stage""";

    private static final String EMERGENCIES = """
            SELECT venue_id, scope, count(*) AS emergencies FROM operations.emergency
             WHERE declared_at > :from AND declared_at <= :now GROUP BY venue_id, scope""";

    /** {@code medianResponse} is null when no venue answered in the window. */
    record Requests(long requests, long customers, long confirmed, long expired, long revived,
                    Duration medianResponse) {
    }

    record Shares(long bookings, long manual, long doubleBookings, long interventions, long ownerReviews,
                  long openReports, long openDeletions) {
    }

    record Attendance(long resolved, long noShows, long events, long corrections) {
    }

    record Engagement(long customers, long reachedTen, long tournaments, long filled, long venues, long reviewed,
                      long referrals, long rewarded) {
    }

    record Figures(Requests requests, Shares shares, Attendance attendance, Engagement engagement,
                   Map<Tags, Ratio> utilisation, Map<Tags, Long> bans, Map<Tags, Long> emergencies) {
    }

    private final JdbcClient jdbc;

    BusinessFigures(DataSource appDataSource) {
        this.jdbc = JdbcClient.create(appDataSource);
    }

    Figures read(Instant now, Duration window) {
        OffsetDateTime until = now.atOffset(ZoneOffset.UTC);
        OffsetDateTime from = until.minus(window);
        Requests requests = sql(REQUESTS, from, until).query((rs, row) -> {
            long median = rs.getLong("median_ms");
            Duration response = rs.wasNull() ? null : Duration.ofMillis(median);
            return new Requests(rs.getLong("requests"), rs.getLong("customers"), rs.getLong("confirmed"),
                    rs.getLong("expired"), rs.getLong("revived"), response);
        }).single();
        Shares shares = sql(SHARES, from, until).query((rs, row) -> new Shares(rs.getLong("bookings"),
                rs.getLong("manual"), rs.getLong("double_bookings"), rs.getLong("interventions"),
                rs.getLong("owner_reviews"), rs.getLong("open_reports"), rs.getLong("open_deletions"))).single();
        Attendance attendance = sql(ATTENDANCE, from, until).query((rs, row) -> new Attendance(rs.getLong("resolved"),
                rs.getLong("no_shows"), rs.getLong("events"), rs.getLong("corrections"))).single();
        Engagement engagement = sql(ENGAGEMENT, from, until).query((rs, row) -> new Engagement(
                rs.getLong("customers"), rs.getLong("reached_ten"), rs.getLong("tournaments"), rs.getLong("filled"),
                rs.getLong("venues"), rs.getLong("reviewed"), rs.getLong("referrals"),
                rs.getLong("rewarded"))).single();
        Map<Tags, Ratio> utilisation = new LinkedHashMap<>();
        sql(UTILISATION, from, until).query(rs -> {
            utilisation.put(Tags.of("venue_id", rs.getString("venue_id")),
                    new Ratio(rs.getLong("reserved"), rs.getLong("open")));
        });
        Map<Tags, Long> bans = new LinkedHashMap<>();
        sql(BANS, from, until).query(rs -> {
            bans.put(Tags.of("stage", rs.getString("stage")), rs.getLong("bans"));
        });
        Map<Tags, Long> emergencies = new LinkedHashMap<>();
        sql(EMERGENCIES, from, until).query(rs -> {
            emergencies.put(Tags.of("venue_id", rs.getString("venue_id"), "type", rs.getString("scope")),
                    rs.getLong("emergencies"));
        });
        return new Figures(requests, shares, attendance, engagement, utilisation, bans, emergencies);
    }

    private JdbcClient.StatementSpec sql(String sql, OffsetDateTime from, OffsetDateTime now) {
        // Typed once here: PostgreSQL cannot infer the type of a parameter used only inside least() or tstzrange().
        String typed = sql.replace(":from", "CAST(:from AS timestamptz)").replace(":now", "CAST(:now AS timestamptz)");
        JdbcClient.StatementSpec statement = jdbc.sql(typed);
        return (typed.contains(":from") ? statement.param("from", from) : statement).param("now", now);
    }
}
