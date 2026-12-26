package ps.e7gz.trust.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.BanConsequenceType;
import ps.e7gz.common.codes.BanInstanceStatus;
import ps.e7gz.trust.api.NoShowPenalties;
import ps.e7gz.trust.api.TrustReplay;

/**
 * {@link NoShowPenalties}: the standing from {@link TrustReplay#timeline}, one replay per Customer of the page; the Ban
 * from the operational history - the qualification a no-show of the booking triggered and how it was consumed
 * ({@code trust.ban_qualification_consumption}: CREATE or EXTEND) - which a later correction never rewrites.
 */
@Component
class JdbcNoShowPenalties implements NoShowPenalties {

    /** The booking's position in the replay; a correction acts at its booking's own instant (FR-TRS-06). */
    static final String POSITIONS = """
            SELECT e.booking_id, min(e.effective_at) AS effective_at,
                   max(e.event_sequence) AS event_sequence
              FROM trust.trust_event e
             WHERE e.booking_id = ANY (CAST(:bookings AS uuid[]))
               AND e.event_type IN ('BOOKING_NO_SHOW','BOOKING_ATTENDED','BOOKING_ATTENDANCE_UNCONFIRMED',
                                    'BOOKING_ATTENDED_INTERRUPTED','NO_SHOW_REVERSED','ATTENDANCE_CORRECTED')
             GROUP BY e.booking_id
            """;

    /** The triggering event is the no-show, or the Admin's correction to ABSENT_NO_SHOW; the latest Ban wins. */
    static final String BANS = """
            SELECT DISTINCT ON (e.booking_id) e.booking_id, c.consequence_type, b.id AS ban_id, b.status,
                   b.activated_at, b.ends_at
              FROM trust.trust_event e
              JOIN trust.ban_qualification q ON q.triggering_event_id = e.id
              JOIN trust.ban_qualification_consumption c ON c.qualification_id = q.id
              JOIN trust.ban_instance b ON b.id = c.ban_instance_id
             WHERE e.booking_id = ANY (CAST(:bookings AS uuid[]))
               AND (e.event_type = 'BOOKING_NO_SHOW'
                    OR (e.event_type = 'ATTENDANCE_CORRECTED' AND e.corrected_outcome = 'ABSENT_NO_SHOW'))
             ORDER BY e.booking_id, c.consumed_at DESC, q.id
            """;

    private final JdbcClient jdbc;
    private final TrustReplay replay;

    JdbcNoShowPenalties(DataSource appDataSource, TrustReplay replay) {
        this.jdbc = JdbcClient.create(appDataSource);
        this.replay = replay;
    }

    private record Position(Instant effectiveAt, long eventSequence) {

        boolean covers(TrustReplay.Step step) {
            int byInstant = step.effectiveAt().compareTo(effectiveAt);
            return byInstant < 0 || (byInstant == 0 && step.eventSequence() <= eventSequence);
        }
    }

    private record Caused(BanConsequenceType result, Ban ban) {
    }

    @Override
    public Map<UUID, Penalty> of(Map<UUID, UUID> customerByBooking) {
        if (customerByBooking.isEmpty()) {
            return Map.of();
        }
        UUID[] bookings = customerByBooking.keySet().toArray(UUID[]::new);
        Map<UUID, Position> positions = new HashMap<>();
        jdbc.sql(POSITIONS).param("bookings", bookings).query(rs -> {
            positions.put(rs.getObject("booking_id", UUID.class), new Position(instant(rs, "effective_at"),
                    rs.getLong("event_sequence")));
        });
        Map<UUID, Caused> caused = new HashMap<>();
        jdbc.sql(BANS).param("bookings", bookings).query(rs -> {
            caused.put(rs.getObject("booking_id", UUID.class), new Caused(
                    BanConsequenceType.valueOf(rs.getString("consequence_type")),
                    new Ban(rs.getObject("ban_id", UUID.class), BanInstanceStatus.valueOf(rs.getString("status")),
                            instant(rs, "activated_at"), instant(rs, "ends_at"))));
        });
        Map<UUID, List<TrustReplay.Step>> timelines = new HashMap<>();
        Map<UUID, Penalty> penalties = new HashMap<>();
        positions.forEach((booking, at) -> {
            List<TrustReplay.Step> timeline = timelines.computeIfAbsent(customerByBooking.get(booking),
                    customer -> replay.timeline(customer, null));
            // The steps are in position order
            TrustReplay.Step after = timeline.stream().filter(at::covers)
                    .reduce((earlier, later) -> later).orElse(null);
            Caused ban = caused.get(booking);
            penalties.put(booking, new Penalty(after == null ? 0 : after.consecutiveNoShows(),
                    after == null ? 0 : after.penaltyStage(), ban == null ? null : ban.result(),
                    ban == null ? null : ban.ban()));
        });
        return penalties;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
