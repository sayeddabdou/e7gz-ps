package ps.e7gz.admin.internal.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;

import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ps.e7gz.common.observability.ReportGauges.Ratio;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-100: the PRD section 4.2 figures against a history small enough to count by hand. March 2061 is this class's own;
 * no other test plants anything in it.
 */
class BusinessFiguresIntegrationTest extends IntegrationTest {

    private static final Instant NOW = Instant.parse("2061-03-31T00:00:00Z");
    private static final Duration WINDOW = Duration.ofDays(30);

    @Autowired BusinessFigures figures;

    @Test
    void everyFigureIsCountedFromTheHistory() {
        SingleConnectionDataSource connection = new SingleConnectionDataSource(
                PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR, true);
        try {
            JdbcClient owner = JdbcClient.create(connection);
            owner.sql("SET session_replication_role = replica").update();
            everyFigure(owner);
        } finally {
            connection.destroy();
        }
    }

    private void everyFigure(JdbcClient owner) {
        ReportSeed.Venue venue = ReportSeed.venue("Figures");
        // Accepted after 60 s; rejected after 240 s; expired then revived; expired for good. One manual. Of 4 requests.
        UUID accepted = booking(venue, "ONLINE", "COMPLETED", null);
        history(owner, accepted, "PENDING", "CONFIRMED", "VENUE", 60);
        attendance(owner, accepted, "ATTENDED");
        UUID rejected = booking(venue, "ONLINE", "REJECTED", "VENUE_REJECTED");
        history(owner, rejected, "PENDING", "REJECTED", "VENUE", 240);
        UUID revived = booking(venue, "ONLINE", "NO_SHOW", null);
        history(owner, revived, "PENDING", "VENUE_RESPONSE_EXPIRED", "SYSTEM", 600);
        history(owner, revived, "AWAITING_CUSTOMER_CONFIRMATION", "CONFIRMED", "CUSTOMER", 700);
        attendance(owner, revived, "ABSENT_NO_SHOW");
        UUID expired = booking(venue, "ONLINE", "REJECTED", "REJECTED_AFTER_EXPIRY");
        history(owner, expired, "PENDING", "VENUE_RESPONSE_EXPIRED", "SYSTEM", 600);
        booking(venue, "MANUAL", "COMPLETED", null);
        event(owner, accepted, "CHECK_IN_RECORDED", "VENUE");
        event(owner, revived, "NO_SHOW_RECORDED", "VENUE");
        // Three Admin actions: a no-show reversal writes its correction beside it, in the same command
        event(owner, revived, "NO_SHOW_REVERSED", "ADMIN");
        event(owner, revived, "ATTENDANCE_CORRECTED", "ADMIN");
        event(owner, accepted, "CHECK_IN_REVERSED", "ADMIN");
        event(owner, rejected, "LATE_PRESENT_REVERSED", "ADMIN");

        reservation(owner, venue.playStation(), accepted, "2061-03-10T16:00:00Z", "2061-03-10T17:00:00Z", null);
        reservation(owner, venue.playStation(), revived, "2061-03-10T18:00:00Z", "2061-03-10T20:00:00Z",
                "2061-03-10T19:00:00Z");
        reservation(owner, venue.playStation(), rejected, "2061-03-10T20:00:00Z", "2061-03-10T21:00:00Z",
                "2061-03-09T20:00:00Z");                                     // given back the day before
        session(owner, venue.id(), "2061-03-10T12:00:00Z", "2061-03-10T22:00:00Z");

        owner.sql("""
                        INSERT INTO operations.emergency (id, scope, venue_id, status, declared_at, expected_end_at,
                                                          declared_period, reason, ended_at)
                        SELECT gen_random_uuid(), 'VENUE', :venue, 'ENDED', d, d + interval '1 hour',
                               tstzrange(d, d + interval '1 hour', '[)'), 'Power cut', d + interval '1 hour'
                          FROM (VALUES (timestamptz '2061-03-05Z'), (timestamptz '2061-03-06Z')) AS at(d)""")
                .param("venue", venue.id()).update();
        UUID filled = ReportSeed.tournament(venue, ps.e7gz.common.codes.Activity.PLAYSTATION, "COMPLETED", "100.00",
                "2061-03-12");
        ReportSeed.tournament(venue, ps.e7gz.common.codes.Activity.PLAYSTATION, "CANCELLED", "100.00", "2061-03-13");
        owner.sql("""
                        INSERT INTO tournament.tournament_history (id, tournament_id, sequence, occurred_at, from_status,
                                                                   to_status, actor_type, correlation_id)
                        VALUES (gen_random_uuid(), :id, 1, '2061-03-12Z', 'WAITING_FOR_PLAYERS', 'CONFIRMED', 'SYSTEM',
                                gen_random_uuid())""").param("id", filled).update();
        alert(owner, "NFR_28_ACTIVE_RESERVATION_OVERLAP");
        alert(owner, "FR_OPS_21_SELLABLE_GAP");

        BusinessFigures.Figures read = figures.read(NOW, WINDOW);

        assertThat(read.requests()).isEqualTo(new BusinessFigures.Requests(4, 4, 2, 2, 1, Duration.ofSeconds(150)));
        assertThat(read.shares().bookings()).isEqualTo(5);
        assertThat(read.shares().manual()).isEqualTo(1);
        assertThat(read.shares().doubleBookings()).as("the overlap only, not another invariant").isEqualTo(1);
        assertThat(read.attendance()).isEqualTo(new BusinessFigures.Attendance(2, 1, 2, 3));
        assertThat(read.engagement().tournaments()).isEqualTo(2);
        assertThat(read.engagement().filled()).isEqualTo(1);
        // 1 h + the 1 h used before the release, of 10 h x 2 rooms
        assertThat(read.utilisation()).containsEntry(Tags.of("venue_id", venue.id().toString()), new Ratio(120, 1200));
        assertThat(read.emergencies())
                .containsEntry(Tags.of("venue_id", venue.id().toString(), "type", "VENUE"), 2L);
    }

    private static UUID booking(ReportSeed.Venue venue, String source, String status, String reason) {
        return ReportSeed.booking(venue, source, status, reason, "2061-03-10");
    }

    private static void history(JdbcClient owner, UUID booking, String from, String to, String actor, int seconds) {
        owner.sql("""
                        INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind,
                                                             from_status, to_status, terminal_reason, actor_type,
                                                             correlation_id)
                        SELECT gen_random_uuid(), :id, 1, timestamptz '2061-03-09T12:00:00Z', 'STATUS_TRANSITION', NULL,
                               'PENDING', NULL, 'CUSTOMER', gen_random_uuid()
                         WHERE NOT EXISTS (SELECT 1 FROM booking.booking_history WHERE booking_id = :id)""")
                .param("id", booking).update();
        owner.sql("""
                        INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind,
                                                             from_status, to_status, terminal_reason, actor_type,
                                                             correlation_id)
                        SELECT gen_random_uuid(), :id, 1 + max(sequence),
                               timestamptz '2061-03-09T12:00:00Z' + make_interval(secs => :seconds),
                               'STATUS_TRANSITION', :from, :to,
                               CASE WHEN :to = 'REJECTED' THEN 'VENUE_REJECTED' END, :actor, gen_random_uuid()
                          FROM booking.booking_history WHERE booking_id = :id""")
                .param("id", booking).param("from", from).param("to", to).param("actor", actor)
                .param("seconds", seconds).update();
    }

    private static void event(JdbcClient owner, UUID booking, String type, String actor) {
        owner.sql("""
                        INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind,
                                                             event_type, actor_type, correlation_id)
                        SELECT gen_random_uuid(), :id, 1 + max(sequence), timestamptz '2061-03-10T17:00:00Z',
                               'BOOKING_EVENT', :type, :actor, gen_random_uuid()
                          FROM booking.booking_history WHERE booking_id = :id""")
                .param("id", booking).param("type", type).param("actor", actor).update();
    }

    private static void attendance(JdbcClient owner, UUID booking, String result) {
        ReportSeed.attendance(booking, result);
    }

    private static void reservation(JdbcClient owner, UUID room, UUID booking, String from, String to,
                                    String releasedAt) {
        owner.sql("""
                        INSERT INTO inventory.resource_reservation (id, resource_id, reservation_type, booking_id,
                                                                    planned_start, planned_end, planned_range,
                                                                    actual_reservation_start,
                                                                    actual_reservation_release_at, release_reason,
                                                                    active_flag, version)
                        SELECT gen_random_uuid(), :room, 'BOOKING', :booking, f, t, tstzrange(f, t, '[)'),
                               timestamptz '2061-03-09T12:00:00Z', coalesce(CAST(:released AS timestamptz), t),
                               'TEST', false, 0
                          FROM (SELECT CAST(:from AS timestamptz) AS f, CAST(:to AS timestamptz) AS t) AS span""")
                .param("room", room).param("booking", booking).param("from", from).param("to", to)
                .param("released", releasedAt).update();
    }

    private static void session(JdbcClient owner, UUID venue, String from, String to) {
        owner.sql("""
                        INSERT INTO venue.operating_session (id, venue_id, opening_template_id, operating_day,
                                                             local_start, local_end, session_period, timezone,
                                                             generated_from_version, generated_at)
                        SELECT gen_random_uuid(), :venue, gen_random_uuid(), '2061-03-10',
                               f AT TIME ZONE 'Africa/Cairo', t AT TIME ZONE 'Africa/Cairo', tstzrange(f, t, '[)'),
                               'Africa/Cairo', 1, now()
                          FROM (SELECT CAST(:from AS timestamptz) AS f, CAST(:to AS timestamptz) AS t) AS span""")
                .param("venue", venue).param("from", from).param("to", to).update();
    }

    private static void alert(JdbcClient owner, String invariant) {
        owner.sql("""
                        INSERT INTO admin.admin_alert (id, kind, severity, subject_type, subject_id, payload,
                                                       correlation_id, created_at, acknowledged_at,
                                                       acknowledged_by_admin_id)
                        VALUES (gen_random_uuid(), 'INVARIANT_VIOLATION', 'SEV_1', 'RESOURCE', gen_random_uuid(),
                                jsonb_build_object('invariant', CAST(:invariant AS text)), gen_random_uuid(),
                                '2061-03-02Z', '2061-03-02Z', gen_random_uuid())""")
                .param("invariant", invariant).update();
    }
}
