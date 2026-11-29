package ps.e7gz.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;
import static ps.e7gz.support.reports.ReportSeed.attendance;
import static ps.e7gz.support.reports.ReportSeed.booking;
import static ps.e7gz.support.reports.ReportSeed.transition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-104 - {@code GET /api/v1/admin/reports/attendance} (FR-AUD-12; PRD §4.2 G4; arch 11 §5.2 R3; D4-D7 of
 * PO-DECISIONS-E7-104): a seeded March 2048 gives exactly the hand-computed attendance mix and check-in capture rate,
 * overall and per venue. Online bookings only; "reached ACTIVE" is a status transition to ACTIVE in the history.
 *
 * <p>Attend Alpha (online, March): COMPLETED ATTENDED x2, COMPLETED ATTENDANCE_UNCONFIRMED, CANCELLED after ACTIVE
 * (admin termination) ATTENDED_INTERRUPTED, NO_SHOW ABSENT_NO_SHOW, CANCELLED before start NOT_APPLICABLE, CONFIRMED
 * unresolved, ACTIVE unresolved. Six reached ACTIVE, two of them ATTENDED: 33.33. Its manual COMPLETED booking and its
 * April booking count nothing. Attend Beta: COMPLETED ATTENDED x2 and a CONFIRMED booking with no attendance record
 * yet. Attend Gamma has only a manual booking, so it is not listed.
 */
@AutoConfigureMockMvc
class AdminAttendanceReportHttpTest extends IntegrationTest {

    private static final String REPORT = "/api/v1/admin/reports/attendance";
    private static final String MARCH = "?from=2048-03-01&to=2048-03-31";

    private static ReportSeed.Venue alpha;
    private static ReportSeed.Venue beta;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccessTokens accessTokens;

    String adminToken;

    @BeforeEach
    void seed() {
        adminToken = accessTokens.issue(AuthSubjectType.ADMIN, anAdmin().create().id());
        if (alpha != null) {
            return;
        }
        alpha = ReportSeed.venue("Attend Alpha");
        completed(alpha, "ATTENDED", "2048-03-02");
        completed(alpha, "ATTENDED", "2048-03-03");
        completed(alpha, "ATTENDANCE_UNCONFIRMED", "2048-03-04");
        UUID terminated = booking(alpha, "ONLINE", "CANCELLED", "ADMIN_CANCELLED", "2048-03-05");
        transition(terminated, 1, "CONFIRMED", "ACTIVE", null);
        transition(terminated, 2, "ACTIVE", "CANCELLED", "ADMIN_CANCELLED");
        attendance(terminated, "ATTENDED_INTERRUPTED");
        UUID noShow = booking(alpha, "ONLINE", "NO_SHOW", null, "2048-03-06");
        transition(noShow, 1, "CONFIRMED", "ACTIVE", null);
        transition(noShow, 2, "ACTIVE", "NO_SHOW", null);
        attendance(noShow, "ABSENT_NO_SHOW");
        UUID cancelled = booking(alpha, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2048-03-07");
        transition(cancelled, 1, "CONFIRMED", "CANCELLED", "CUSTOMER_CANCELLED");
        attendance(cancelled, "NOT_APPLICABLE");
        attendance(booking(alpha, "ONLINE", "CONFIRMED", null, "2048-03-20"), null);
        UUID running = booking(alpha, "ONLINE", "ACTIVE", null, "2048-03-21");
        transition(running, 1, "CONFIRMED", "ACTIVE", null);
        attendance(running, null);
        UUID manual = booking(alpha, "MANUAL", "COMPLETED", null, "2048-03-08");
        transition(manual, 1, "CONFIRMED", "ACTIVE", null);
        attendance(manual, "NOT_APPLICABLE");
        completed(alpha, "ATTENDED", "2048-04-01");
        beta = ReportSeed.venue("Attend Beta");
        completed(beta, "ATTENDED", "2048-03-10");
        completed(beta, "ATTENDED", "2048-03-11");
        booking(beta, "ONLINE", "CONFIRMED", null, "2048-03-12");
        ReportSeed.Venue gamma = ReportSeed.venue("Attend Gamma");
        attendance(booking(gamma, "MANUAL", "COMPLETED", null, "2048-03-12"), "NOT_APPLICABLE");
    }

    @Test
    void theMixAndTheCaptureRateOfEveryVenueAreTheHandComputedOnes() throws Exception {
        JsonNode data = report(MARCH);

        assertThat(data.path("from").asText()).isEqualTo("2048-03-01");
        assertThat(data.path("venueId").isNull()).isTrue();
        JsonNode overall = data.path("overall");
        assertThat(mix(overall)).containsExactly("ATTENDED 4 50.00", "ATTENDANCE_UNCONFIRMED 1 12.50",
                "ATTENDED_INTERRUPTED 1 12.50", "ABSENT_NO_SHOW 1 12.50", "NOT_APPLICABLE 1 12.50");
        assertThat(overall.path("resolved").asLong()).isEqualTo(8);
        assertThat(overall.path("unresolved").asLong()).isEqualTo(3);
        assertThat(overall.path("reachedActive").asLong()).isEqualTo(8);
        assertThat(overall.path("attendedOfReachedActive").asLong()).isEqualTo(4);
        assertRate(overall.path("checkInCaptureRate"), 4, 8, "50.00");

        JsonNode venues = data.path("venues");
        assertThat(names(venues)).as("online bookings only, by venue name").containsExactly("Attend Alpha",
                "Attend Beta");
        JsonNode a = venues.get(0);
        assertThat(a.path("venueId").asText()).isEqualTo(alpha.id().toString());
        assertThat(mix(a.path("attendance"))).containsExactly("ATTENDED 2 33.33", "ATTENDANCE_UNCONFIRMED 1 16.67",
                "ATTENDED_INTERRUPTED 1 16.67", "ABSENT_NO_SHOW 1 16.67", "NOT_APPLICABLE 1 16.67");
        assertThat(a.path("attendance").path("unresolved").asLong()).isEqualTo(2);
        assertThat(a.path("attendance").path("reachedActive").asLong())
                .as("the terminated, the no-show and the running booking reached ACTIVE too").isEqualTo(6);
        assertRate(a.path("attendance").path("checkInCaptureRate"), 2, 6, "33.33");
        JsonNode b = venues.get(1);
        assertThat(b.path("attendance").path("unresolved").asLong()).as("no attendance record yet").isEqualTo(1);
        assertRate(b.path("attendance").path("checkInCaptureRate"), 2, 2, "100.00");
    }

    @Test
    void oneVenueIsItsOwnOverall() throws Exception {
        JsonNode data = report(MARCH + "&venueId=" + beta.id());

        assertThat(data.path("venueId").asText()).isEqualTo(beta.id().toString());
        assertThat(names(data.path("venues"))).containsExactly("Attend Beta");
        assertThat(mix(data.path("overall"))).containsExactly("ATTENDED 2 100.00", "ATTENDANCE_UNCONFIRMED 0 0.00",
                "ATTENDED_INTERRUPTED 0 0.00", "ABSENT_NO_SHOW 0 0.00", "NOT_APPLICABLE 0 0.00");
        assertRate(data.path("overall").path("checkInCaptureRate"), 2, 2, "100.00");
    }

    @Test
    void aRangeWithNoOnlineBookingIsEmptyWithNoPercent() throws Exception {
        JsonNode data = report("?from=2048-06-01&to=2048-06-30");

        assertThat(data.path("venues")).isEmpty();
        assertThat(data.path("overall").path("resolved").asLong()).isZero();
        assertRate(data.path("overall").path("checkInCaptureRate"), 0, 0, null);
        data.path("overall").path("results")
                .forEach(r -> assertThat(r.path("share").path("percent").isNull()).isTrue());
    }

    @Test
    void aBadRangeIsValidationFailedAndOnlyAnAdminReadsIt() throws Exception {
        MvcResult backwards = call("?from=2048-03-02&to=2048-03-01", adminToken);
        assertThat(backwards.getResponse().getStatus()).isEqualTo(400);
        assertThat(json.readTree(backwards.getResponse().getContentAsString()).path("error").path("field").asText())
                .isEqualTo("to");
        assertThat(call("?from=2048-01-01&to=2049-01-01", adminToken).getResponse().getStatus())
                .as("367 days").isEqualTo(400);
        assertThat(call("?from=2048-03-01", adminToken).getResponse().getStatus()).isEqualTo(400);
        String venueToken = accessTokens.issue(AuthSubjectType.VENUE, alpha.account());
        assertThat(call(MARCH, venueToken).getResponse().getStatus()).isEqualTo(403);
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** An online COMPLETED booking that went through ACTIVE, with {@code result}. */
    private static void completed(ReportSeed.Venue venue, String result, String businessDate) {
        UUID id = booking(venue, "ONLINE", "COMPLETED", null, businessDate);
        transition(id, 1, "CONFIRMED", "ACTIVE", null);
        transition(id, 2, "ACTIVE", "COMPLETED", null);
        attendance(id, result);
    }

    private JsonNode report(String query) throws Exception {
        MvcResult result = call(query, adminToken);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private MvcResult call(String query, String token) throws Exception {
        return mvc.perform(get(REPORT + query).header("Authorization", "Bearer " + token)).andReturn();
    }

    private static void assertRate(JsonNode rate, long numerator, long denominator, String percent) {
        assertThat(rate.path("numerator").asLong()).isEqualTo(numerator);
        assertThat(rate.path("denominator").asLong()).isEqualTo(denominator);
        if (percent == null) {
            assertThat(rate.path("percent").isNull()).isTrue();
        } else {
            assertThat(rate.path("percent").asText()).isEqualTo(percent);
        }
    }

    private static List<String> mix(JsonNode figures) {
        List<String> mix = new ArrayList<>();
        figures.path("results").forEach(r -> mix.add(r.path("result").asText() + " " + r.path("count").asLong() + " "
                + r.path("share").path("percent").asText()));
        return mix;
    }

    private static List<String> names(JsonNode venues) {
        List<String> names = new ArrayList<>();
        venues.forEach(v -> names.add(v.path("venueName").asText()));
        return names;
    }
}
