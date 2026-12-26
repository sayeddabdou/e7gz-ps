package ps.e7gz.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import ps.e7gz.booking.internal.BookingFlows;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;

/**
 * E7-100 (PO decisions 19 Oct and 26 Dec 2026): a FAILED BOOKING_START, restarted by the Platform Admin with a reason,
 * runs again and starts the booking; the restart is audited, and only a FAILED job can be restarted.
 */
@AutoConfigureMockMvc
class AdminFailedJobHttpTest extends IntegrationTest {

    private static final String PATH = "/api/v1/admin/failed-jobs";

    @Autowired MockMvc mvc;
    @Autowired AccessTokens tokens;
    @Autowired ApplicationContext context;
    @Autowired DataSource appDataSource;
    @Autowired ObjectMapper json;

    private JdbcClient db;
    private BookingFlows flows;
    private UUID admin;
    private String token;
    private CorrelationId.Scope correlation;

    @BeforeEach
    void setUp() {
        db = JdbcClient.create(appDataSource);
        flows = BookingFlows.of(context);
        admin = anAdmin().create().id();
        token = tokens.issue(AuthSubjectType.ADMIN, admin);
        correlation = CorrelationId.open(CorrelationId.generate());
    }

    @AfterEach
    void tearDown() {
        correlation.close();
    }

    @Test
    void aFailedBookingStartRestartedByTheAdminRunsAgain() throws Exception {
        BookingFlows.Booking booking = flows.confirmedWithOverdueStart(Duration.ofSeconds(5));
        flows.makeStartDue(booking);
        UUID job = failedStart(booking);
        assertThat(flows.fireStartIfDue(booking)).as("a FAILED job never fires").isFalse();
        assertThat(bookingStatus(booking)).isEqualTo("CONFIRMED");
        JsonNode listed = listed(job);
        assertThat(listed.path("type").asText()).isEqualTo("BOOKING_START");
        assertThat(listed.path("subjectId").asText()).isEqualTo(booking.bookingId().toString());
        assertThat(listed.path("attempts").asInt()).isEqualTo(5);
        assertThat(listed.path("error").asText()).as("the class, never the message").isEqualTo("java.lang.Boom");

        restart(job, "  The database was down.  ").andExpect(status().isNoContent());

        assertThat(db.sql("SELECT status || attempt FROM technical.scheduled_job WHERE id = :id").param("id", job)
                .query(String.class).single()).isEqualTo("PENDING0");
        assertThat(listed(job)).isNull();
        assertThat(flows.fireStartIfDue(booking)).isTrue();
        assertThat(bookingStatus(booking)).isEqualTo("ACTIVE");
        assertThat(db.sql("""
                        SELECT concat_ws('|', actor_type, actor_id, subject_type, reason, previous_state, new_state,
                                         payload->>'jobType', payload->>'subjectId')
                          FROM audit.audit_event WHERE action = 'FAILED_JOB_RESTARTED' AND subject_id = :id""")
                .param("id", job).query(String.class).list()).containsExactly(String.join("|", "ADMIN",
                        admin.toString(), "SCHEDULED_JOB", "The database was down.", "FAILED", "PENDING",
                        "BOOKING_START", booking.bookingId().toString()));
    }

    @Test
    void onlyAFailedJobIsRestartedAndOnlyOnce() throws Exception {
        BookingFlows.Booking booking = flows.confirmedWithOverdueStart(Duration.ofSeconds(5));
        UUID job = jobOf(booking);
        restart(job, "Try").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ADMIN_ACTION_NOT_ALLOWED"));

        failedStart(booking);
        restart(job, "Try").andExpect(status().isNoContent());
        restart(job, "Try again").andExpect(status().isConflict());
        restart(UUID.randomUUID(), "Try").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void theReasonIsMandatoryAndTheRouteIsTheAdminsAlone() throws Exception {
        BookingFlows.Booking booking = flows.confirmedWithOverdueStart(Duration.ofSeconds(5));
        UUID job = failedStart(booking);

        for (String body : new String[] {"{}", "{\"reason\": \"   \"}"}) {
            mvc.perform(post(PATH + "/" + job + "/restart").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.error.field").value("reason"));
        }
        String venue = tokens.issue(AuthSubjectType.VENUE, booking.venueAccountId());
        mvc.perform(get(PATH).header("Authorization", "Bearer " + venue)).andExpect(status().isForbidden());
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        assertThat(db.sql("SELECT status FROM technical.scheduled_job WHERE id = :id").param("id", job)
                .query(String.class).single()).isEqualTo("FAILED");
    }

    private ResultActions restart(UUID job, String reason) throws Exception {
        return mvc.perform(post(PATH + "/" + job + "/restart").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("reason", reason))));
    }

    /** The job in the list, or null. */
    private JsonNode listed(UUID job) throws Exception {
        JsonNode all = json.readTree(mvc.perform(get(PATH).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        for (JsonNode one : all) {
            if (one.path("id").asText().equals(job.toString())) {
                return one;
            }
        }
        return null;
    }

    private UUID jobOf(BookingFlows.Booking booking) {
        return db.sql("SELECT id FROM technical.scheduled_job WHERE idempotency_key = :key")
                .param("key", BookingFlows.bookingStartKey(booking.bookingId())).query(UUID.class).single();
    }

    /** As the worker leaves it after its last attempt. */
    private UUID failedStart(BookingFlows.Booking booking) {
        UUID job = jobOf(booking);
        SingleConnectionDataSource connection = new SingleConnectionDataSource(
                PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR, true);
        try {
            JdbcClient owner = JdbcClient.create(connection);
            owner.sql("SET session_replication_role = replica").update();
            owner.sql("""
                            UPDATE technical.scheduled_job SET status = 'FAILED', attempt = 5, completed_at = now(),
                                   last_error = 'java.lang.Boom: customer Mona +201012345678'
                             WHERE id = :id""").param("id", job).update();
        } finally {
            connection.destroy();
        }
        return job;
    }

    private String bookingStatus(BookingFlows.Booking booking) {
        return db.sql("SELECT status FROM booking.booking WHERE id = :id").param("id", booking.bookingId())
                .query(String.class).single();
    }
}
