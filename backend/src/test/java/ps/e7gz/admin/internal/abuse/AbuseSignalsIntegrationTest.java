package ps.e7gz.admin.internal.abuse;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.aUser;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ps.e7gz.admin.api.AdminAlerts;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-100: each attendance signal at the PO's thresholds (26 Dec 2026) - silent just under, one alert at it - and
 * nothing but the alert is written. Every test has its own venue; the window ends on 20 Mar 2060, a month no other test
 * plants bookings in.
 */
class AbuseSignalsIntegrationTest extends IntegrationTest {

    private static final Instant NOW = Instant.parse("2060-03-20T02:30:00Z");
    private static final Instant VERIFIED_AT = NOW.minus(Duration.ofDays(5));

    @Autowired DataSource appDataSource;
    @Autowired AdminAlerts alerts;
    @Autowired AbuseSignalProperties thresholds;

    private JdbcClient db;
    private JdbcClient owner;
    private SingleConnectionDataSource ownerConnection;
    private CorrelationId.Scope correlation;
    private ReportSeed.Venue venue;

    @BeforeEach
    void setUp() {
        db = JdbcClient.create(appDataSource);
        ownerConnection = new SingleConnectionDataSource(PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR,
                true);
        owner = JdbcClient.create(ownerConnection);
        owner.sql("SET session_replication_role = replica").update();
        correlation = CorrelationId.open(CorrelationId.generate());
        venue = ReportSeed.venue("Signals " + UUID.randomUUID());
    }

    @AfterEach
    void tearDown() {
        correlation.close();
        // Dated in 2060, they would stay the newest status changes of the Admin's Verified Players list for other tests
        owner.sql("DELETE FROM trust.verified_player_transition WHERE occurred_at = :at")
                .param("at", utc(VERIFIED_AT)).update();
        ownerConnection.destroy();
    }

    @Test
    void nearlyEveryBookingCheckedIn() {
        checkedIn(29, 5);
        detect();
        assertThat(signals()).isEmpty();                                 // 100 %, but only 29 bookings

        checkedIn(1, 5);
        detect();
        assertThat(signals()).containsExactly(Map.of("signal", "CHECK_IN_RATE", "matched", "30", "total", "30"));
    }

    @Test
    void checkInsReversed() {
        List<UUID> bookings = checkedIn(20, 5);
        events(bookings, "CHECK_IN_RECORDED");
        events(bookings.subList(0, 2), "CHECK_IN_REVERSED");
        detect();
        assertThat(signals()).isEmpty();                                 // 10 %, but only 2

        events(bookings.subList(2, 3), "CHECK_IN_REVERSED");
        detect();
        assertThat(signals()).containsExactly(
                Map.of("signal", "CHECK_IN_REVERSALS", "matched", "3", "total", "20"));
    }

    @Test
    void verifiedPlayersMadeAtOneVenue() {
        ReportSeed.Venue elsewhere = ReportSeed.venue("Elsewhere " + UUID.randomUUID());
        for (int i = 0; i < 4; i++) {
            becameVerified(8, elsewhere);
        }
        becameVerified(7, elsewhere);
        detect();
        assertThat(signals()).isEmpty();                                 // the fifth had only 7 of 10 here

        becameVerified(8, elsewhere);
        detect();
        assertThat(signals()).containsExactly(Map.of("signal", "VERIFIED_PLAYER_CONCENTRATION", "matched", "5"));
    }

    @Test
    void checkInsJustBeforeTheDeadline() {
        checkedIn(9, 14);
        checkedIn(10, 12);                                               // 3 minutes before it: in good time
        detect();
        assertThat(signals()).isEmpty();                                 // 47 %, but only 9

        checkedIn(1, 13);
        detect();
        assertThat(signals()).containsExactly(
                Map.of("signal", "LAST_MINUTE_CHECK_INS", "matched", "10", "total", "20"));
    }

    @Test
    void manyLatePresents() {
        latePresent(4, null);
        noShows(16);
        detect();
        assertThat(signals()).isEmpty();                                 // 20 %, but only 4

        latePresent(1, null);
        detect();
        assertThat(signals()).containsExactly(
                Map.of("signal", "LATE_PRESENT_RATE", "matched", "5", "total", "21"));
    }

    @Test
    void latePresentAgainAndAgainForOneCustomer() {
        UUID customer = aUser().verified().create().id();
        noShows(20);
        latePresent(2, customer);
        detect();
        assertThat(signals()).isEmpty();

        latePresent(1, customer);
        detect();
        assertThat(signals()).containsExactly(Map.of("signal", "LATE_PRESENT_SAME_CUSTOMER", "matched", "3",
                "userId", customer.toString()));
    }

    @Test
    void latePresentsReversed() {
        List<UUID> bookings = noShows(3);
        events(bookings.subList(0, 2), "LATE_PRESENT_REVERSED");
        detect();
        assertThat(signals()).isEmpty();

        events(bookings.subList(2, 3), "LATE_PRESENT_REVERSED");
        detect();
        assertThat(signals()).containsExactly(Map.of("signal", "LATE_PRESENT_REVERSALS", "matched", "3"));
    }

    @Test
    void oneCustomerAtOneVenueAllTheTime() {
        UUID customer = aUser().verified().create().id();
        List<UUID> bookings = checkedIn(14, 5);
        noShows(5);
        bookings.forEach(booking -> customer(booking, customer));
        detect();
        assertThat(signals()).isEmpty();

        customer(checkedIn(1, 5).getFirst(), customer);
        detect();
        assertThat(signals()).containsExactly(Map.of("signal", "REPEATED_CUSTOMER_AT_VENUE", "matched", "15",
                "userId", customer.toString()));
    }

    /** Once per window, acknowledged or not; a RISK alert about the venue; and not one other row changes. */
    @Test
    void aSignalIsRaisedOnceAndChangesNothingElse() {
        checkedIn(30, 5);
        String before = everythingElse();

        detect();
        detect();

        assertThat(signals()).hasSize(1);
        assertThat(db.sql("SELECT kind || ' ' || severity || ' ' || subject_type FROM admin.admin_alert "
                + "WHERE subject_id = :venue").param("venue", venue.id()).query(String.class).single())
                .isEqualTo("ADMIN_ATTENDANCE_ABUSE_SIGNAL RISK VENUE");
        assertThat(everythingElse()).as("no trust, venue or booking row (NFR-31)").isEqualTo(before);

        owner.sql("UPDATE admin.admin_alert SET acknowledged_at = created_at, acknowledged_by_admin_id = :admin "
                + "WHERE subject_id = :venue").param("admin", UUID.randomUUID()).param("venue", venue.id()).update();
        owner.sql("UPDATE admin.admin_alert SET created_at = :at, acknowledged_at = :at WHERE subject_id = :venue")
                .param("at", utc(NOW.minus(Duration.ofDays(29)))).param("venue", venue.id()).update();
        detect();
        assertThat(signals()).as("the same window").hasSize(1);

        owner.sql("UPDATE admin.admin_alert SET created_at = :at, acknowledged_at = :at WHERE subject_id = :venue")
                .param("at", utc(NOW.minus(Duration.ofDays(31)))).param("venue", venue.id()).update();
        detect();
        assertThat(signals()).as("a window later").hasSize(2);
    }

    // ------------------------------------------------------------------------------------------------------ helpers

    private void detect() {
        new AbuseSignals(appDataSource, alerts, thresholds, Clock.fixed(NOW, ZoneOffset.UTC)).detect();
    }

    /** The payloads of this venue's alerts, as text, without the window. */
    private List<Map<String, String>> signals() {
        return db.sql("SELECT id, payload - 'windowDays' AS payload FROM admin.admin_alert WHERE subject_id = :venue")
                .param("venue", venue.id())
                .query((rs, row) -> rs.getObject("id", UUID.class)).list().stream()
                .map(id -> {
                    Map<String, String> facts = new java.util.HashMap<>();
                    db.sql("SELECT key, value FROM admin.admin_alert a, jsonb_each_text(a.payload - 'windowDays') "
                            + "WHERE a.id = :id").param("id", id).query(rs -> {
                                facts.put(rs.getString("key"), rs.getString("value"));
                            });
                    return facts;
                }).toList();
    }

    /** {@code count} ATTENDED bookings of different customers, checked in {@code minutes} after their start. */
    private List<UUID> checkedIn(int count, int minutes) {
        return plant(count, venue, "ATTENDED", "check_in_at", minutes, null);
    }

    private void latePresent(int count, UUID customer) {
        plant(count, venue, "ATTENDANCE_UNCONFIRMED", "late_present_at", 20, customer);
    }

    private List<UUID> noShows(int count) {
        return plant(count, venue, "ABSENT_NO_SHOW", "no_show_at", 30, null);
    }

    private List<UUID> plant(int count, ReportSeed.Venue at, String result, String evidence, int minutes,
                             UUID customer) {
        return java.util.stream.IntStream.range(0, count).mapToObj(i -> {
            UUID booking = ReportSeed.booking(at, "ONLINE", "ABSENT_NO_SHOW".equals(result) ? "NO_SHOW" : "COMPLETED",
                    null, "2060-03-10");
            owner.sql("INSERT INTO attendance.attendance_record (id, booking_id, result, resolved_at, " + evidence
                            + ", recorded_by_venue_account_id) SELECT gen_random_uuid(), id, :result, end_at, "
                            + "start_at + make_interval(mins => :minutes), :account FROM booking.booking WHERE id = :id")
                    .param("result", result).param("minutes", minutes).param("account", at.account())
                    .param("id", booking).update();
            if (customer != null) {
                customer(booking, customer);
            }
            return booking;
        }).toList();
    }

    private void customer(UUID booking, UUID customer) {
        owner.sql("UPDATE booking.booking SET customer_id = :customer, commitment_period = NULL WHERE id = :id")
                .param("customer", customer).param("id", booking).update();
    }

    private void events(List<UUID> bookings, String type) {
        for (UUID booking : bookings) {
            owner.sql("""
                            INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind,
                                                                 event_type, actor_type, correlation_id)
                            SELECT gen_random_uuid(), :id, 1 + (SELECT count(*) FROM booking.booking_history
                                                                 WHERE booking_id = :id),
                                   :at, 'BOOKING_EVENT', :type, 'SYSTEM', gen_random_uuid()""")
                    .param("id", booking).param("at", utc(NOW.minus(Duration.ofDays(9)))).param("type", type).update();
        }
    }

    /** A customer VERIFIED in the window after 10 attended bookings, {@code here} of them at the test's venue. */
    private void becameVerified(int here, ReportSeed.Venue elsewhere) {
        UUID customer = aUser().verified().create().id();
        plant(here, venue, "ATTENDED", "late_present_at", 20, null).forEach(b -> hide(b, customer));
        plant(10 - here, elsewhere, "ATTENDED", "late_present_at", 20, null).forEach(b -> hide(b, customer));
        owner.sql("""
                        INSERT INTO trust.verified_player_transition (id, user_id, transition_id, from_status, to_status,
                                                                      occurred_at, cause)
                        VALUES (gen_random_uuid(), :user, gen_random_uuid(), 'NOT_VERIFIED', 'VERIFIED', :at,
                                'TRUST_QUALIFICATION')""")
                .param("user", customer).param("at", utc(VERIFIED_AT)).update();
    }

    /** Before the window, and with no evidence: seen by the Verified Player signal, not by the others. */
    private void hide(UUID booking, UUID customer) {
        customer(booking, customer);
        owner.sql("UPDATE attendance.attendance_record SET late_present_at = NULL WHERE booking_id = :id")
                .param("id", booking).update();
        owner.sql("UPDATE booking.booking SET start_at = start_at - interval '40 days', end_at = end_at - "
                + "interval '40 days' WHERE id = :id").param("id", booking).update();
    }

    private String everythingElse() {
        return owner.sql("""
                        SELECT (SELECT md5(string_agg(b::text, '' ORDER BY b.id)) FROM booking.booking b
                                 WHERE b.venue_id = :venue)
                            || (SELECT md5(string_agg(v::text, '')) FROM venue.venue v WHERE v.id = :venue)
                            || (SELECT count(*) FROM trust.trust_event)
                            || (SELECT count(*) FROM booking.booking_history)
                            || (SELECT count(*) FROM attendance.attendance_record)""")
                .param("venue", venue.id()).query(String.class).single();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
