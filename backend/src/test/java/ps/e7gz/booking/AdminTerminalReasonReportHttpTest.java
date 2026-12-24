package ps.e7gz.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;
import static ps.e7gz.support.reports.ReportSeed.booking;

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
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-104 - {@code GET /api/v1/admin/reports/terminal-reasons} (FR-AUD-11; PRD §4.2 G3; D1-D3 of
 * PO-DECISIONS-E7-104): a seeded March 2047 at two venues gives exactly the hand-computed distribution. The month is
 * this class's own, so other tests' bookings on the shared database never fall in range. Planted once per JVM.
 *
 * <p>Venue A, business dates in March: COMPLETED x4 (two online, two manual), NO_SHOW x1, CUSTOMER_CANCELLED x2,
 * VENUE_REJECTED, RESOURCE_OWNER_REVIEW_REQUIRED, VENUE_ACCOUNT_DISABLED, VENUE_CANCELLED_MANUAL_BOOKING (manual),
 * USER_BANNED = 12 terminal; plus PENDING, CONFIRMED and ACTIVE (not terminal) and two outside the month. On 10 March:
 * one COMPLETED and one CUSTOMER_CANCELLED. Venue B: COMPLETED x2, ADMIN_CANCELLED = 3 terminal.
 */
@AutoConfigureMockMvc
class AdminTerminalReasonReportHttpTest extends IntegrationTest {

    private static final String REPORT = "/api/v1/admin/reports/terminal-reasons";
    private static final String MARCH = "?from=2047-03-01&to=2047-03-31";

    private static ReportSeed.Venue venueA;
    private static ReportSeed.Venue venueB;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccessTokens accessTokens;

    String adminToken;

    @BeforeEach
    void seed() {
        adminToken = accessTokens.issue(AuthSubjectType.ADMIN, anAdmin().create().id());
        if (venueA != null) {
            return;
        }
        venueA = ReportSeed.venue("Report Venue A");
        booking(venueA, "ONLINE", "COMPLETED", null, "2047-03-10");
        booking(venueA, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2047-03-10");
        booking(venueA, "ONLINE", "COMPLETED", null, "2047-03-20");
        booking(venueA, "MANUAL", "COMPLETED", null, "2047-03-20");
        booking(venueA, "MANUAL", "COMPLETED", null, "2047-03-31");
        booking(venueA, "ONLINE", "NO_SHOW", null, "2047-03-20");
        booking(venueA, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2047-03-20");
        booking(venueA, "ONLINE", "REJECTED", "VENUE_REJECTED", "2047-03-20");
        booking(venueA, "ONLINE", "CANCELLED", "RESOURCE_OWNER_REVIEW_REQUIRED", "2047-03-20");
        booking(venueA, "ONLINE", "CANCELLED", "VENUE_ACCOUNT_DISABLED", "2047-03-20");
        booking(venueA, "MANUAL", "CANCELLED", "VENUE_CANCELLED_MANUAL_BOOKING", "2047-03-01");
        booking(venueA, "ONLINE", "CANCELLED", "USER_BANNED", "2047-03-20");
        booking(venueA, "ONLINE", "PENDING", null, "2047-03-21");
        booking(venueA, "ONLINE", "CONFIRMED", null, "2047-03-21");
        booking(venueA, "ONLINE", "ACTIVE", null, "2047-03-21");
        booking(venueA, "ONLINE", "COMPLETED", null, "2047-04-01");
        booking(venueA, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2047-02-28");
        venueB = ReportSeed.venue("Report Venue B");
        booking(venueB, "ONLINE", "COMPLETED", null, "2047-03-05");
        booking(venueB, "MANUAL", "COMPLETED", null, "2047-03-05");
        booking(venueB, "ONLINE", "CANCELLED", "ADMIN_CANCELLED", "2047-03-06");
    }

    @Test
    void everyVenueInMarchGivesTheHandComputedDistribution() throws Exception {
        JsonNode data = report(MARCH);

        assertThat(data.path("from").asText()).isEqualTo("2047-03-01");
        assertThat(data.path("to").asText()).isEqualTo("2047-03-31");
        assertThat(data.path("venueId").isNull()).isTrue();
        assertThat(data.path("terminalBookings").asLong()).isEqualTo(15);
        assertThat(data.path("completed").asLong()).isEqualTo(6);
        assertThat(data.path("noShow").asLong()).isEqualTo(1);
        assertThat(data.path("reasoned").asLong()).isEqualTo(8);
        assertThat(data.path("unreasoned").asLong()).as("target zero (PRD §4.2)").isZero();
        assertRate(data.path("operationallyCausedRate"), 4, 15, "26.67");
        assertThat(causes(data)).containsExactly("CUSTOMER 2 13.33", "VENUE 2 13.33", "OPERATIONAL 1 6.67",
                "PLATFORM 3 20.00");
        JsonNode reasons = data.path("reasons");
        assertThat(reasons).as("every reason, zero or not, in the enum order")
                .hasSize(BookingTerminalReason.values().length);
        assertThat(reasons.get(0).path("reason").asText()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(reason(data, "CUSTOMER_CANCELLED")).isEqualTo("CUSTOMER CUSTOMER 2 13.33");
        assertThat(reason(data, "VENUE_CANCELLED_MANUAL_BOOKING")).isEqualTo("VENUE VENUE 1 6.67");
        assertThat(reason(data, "RESOURCE_OWNER_REVIEW_REQUIRED"))
                .isEqualTo("OPERATIONAL_INTERRUPTION OPERATIONAL 1 6.67");
        assertThat(reason(data, "VENUE_ACCOUNT_DISABLED")).isEqualTo("PLATFORM_SYSTEM PLATFORM 1 6.67");
        assertThat(reason(data, "USER_BANNED")).isEqualTo("TRUST_ACCOUNT PLATFORM 1 6.67");
        assertThat(reason(data, "ADMIN_CANCELLED")).isEqualTo("ADMIN PLATFORM 1 6.67");
        assertThat(reason(data, "VENUE_CLOSURE")).as("a reason nobody produced").isEqualTo("VENUE VENUE 0 0.00");
    }

    /** PCR-016 item 5 (E7-127): a deleted account's cancellation counts with a Ban's, under PLATFORM. */
    @Test
    void anAccountDeletionCountsUnderThePlatformCause() throws Exception {
        ReportSeed.Venue venue = ReportSeed.venue("Report Venue C");
        booking(venue, "ONLINE", "CANCELLED", "ACCOUNT_DELETED", "2047-05-10");
        booking(venue, "ONLINE", "COMPLETED", null, "2047-05-10");

        JsonNode data = report("?from=2047-05-01&to=2047-05-31&venueId=" + venue.id());

        assertThat(reason(data, "ACCOUNT_DELETED")).isEqualTo("TRUST_ACCOUNT PLATFORM 1 50.00");
        assertThat(causes(data)).containsExactly("CUSTOMER 0 0.00", "VENUE 0 0.00", "OPERATIONAL 0 0.00",
                "PLATFORM 1 50.00");
        assertRate(data.path("operationallyCausedRate"), 1, 2, "50.00");
        assertThat(data.path("unreasoned").asLong()).isZero();
    }

    @Test
    void oneVenueCountsOnlyItsOwnBookings() throws Exception {
        JsonNode data = report(MARCH + "&venueId=" + venueA.id());

        assertThat(data.path("venueId").asText()).isEqualTo(venueA.id().toString());
        assertThat(data.path("terminalBookings").asLong()).isEqualTo(12);
        assertThat(data.path("completed").asLong()).isEqualTo(4);
        assertThat(data.path("reasoned").asLong()).isEqualTo(7);
        assertRate(data.path("operationallyCausedRate"), 3, 12, "25.00");
        assertThat(causes(data)).containsExactly("CUSTOMER 2 16.67", "VENUE 2 16.67", "OPERATIONAL 1 8.33",
                "PLATFORM 2 16.67");
        assertThat(reason(data, "ADMIN_CANCELLED")).isEqualTo("ADMIN PLATFORM 0 0.00");
    }

    @Test
    void oneBusinessDateIsItsOwnRange() throws Exception {
        JsonNode data = report("?from=2047-03-10&to=2047-03-10&venueId=" + venueA.id());

        assertThat(data.path("terminalBookings").asLong()).isEqualTo(2);
        assertThat(data.path("completed").asLong()).isEqualTo(1);
        assertRate(data.path("operationallyCausedRate"), 0, 2, "0.00");
        assertThat(causes(data)).containsExactly("CUSTOMER 1 50.00", "VENUE 0 0.00", "OPERATIONAL 0 0.00",
                "PLATFORM 0 0.00");
    }

    @Test
    void aRangeWithNoTerminalBookingIsAllZeroWithNoPercent() throws Exception {
        JsonNode data = report("?from=2047-06-01&to=2047-06-30");

        assertThat(data.path("terminalBookings").asLong()).isZero();
        assertRate(data.path("operationallyCausedRate"), 0, 0, null);
        data.path("causes").forEach(cause -> assertThat(cause.path("share").path("percent").isNull()).isTrue());
        assertThat(report(MARCH + "&venueId=" + UUID.randomUUID()).path("terminalBookings").asLong())
                .as("an unknown venue is an empty report, not 404").isZero();
    }

    @Test
    void aBadRangeIsValidationFailed() throws Exception {
        assertField(call("?from=2047-03-02&to=2047-03-01", adminToken), "to");
        assertField(call("?from=2047-01-01&to=2048-01-02", adminToken), "to");
        assertThat(status(call("?from=2047-01-01&to=2048-01-01", adminToken))).as("366 days is allowed")
                .isEqualTo(200);
        assertThat(status(call("?to=2047-03-01", adminToken))).isEqualTo(400);
        assertThat(status(call("?from=2047-03-01&to=03/31/2047", adminToken))).isEqualTo(400);
    }

    @Test
    void onlyAPlatformAdminReadsIt() throws Exception {
        String venueToken = accessTokens.issue(AuthSubjectType.VENUE, venueA.account());

        assertThat(status(call(MARCH, venueToken))).isEqualTo(403);
        assertThat(status(mvc.perform(get(REPORT + MARCH)).andReturn())).isEqualTo(401);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private JsonNode report(String query) throws Exception {
        MvcResult result = call(query, adminToken);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private MvcResult call(String query, String token) throws Exception {
        return mvc.perform(get(REPORT + query).header("Authorization", "Bearer " + token)).andReturn();
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private void assertField(MvcResult result, String field) throws Exception {
        assertThat(status(result)).isEqualTo(400);
        JsonNode error = json.readTree(result.getResponse().getContentAsString()).path("error");
        assertThat(error.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.path("field").asText()).isEqualTo(field);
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

    private static List<String> causes(JsonNode data) {
        List<String> causes = new ArrayList<>();
        data.path("causes").forEach(c -> causes.add(c.path("cause").asText() + " " + c.path("count").asLong() + " "
                + c.path("share").path("percent").asText()));
        return causes;
    }

    private static String reason(JsonNode data, String reason) {
        for (JsonNode r : data.path("reasons")) {
            if (r.path("reason").asText().equals(reason)) {
                return r.path("group").asText() + " " + r.path("cause").asText() + " " + r.path("count").asLong()
                        + " " + r.path("share").path("percent").asText();
            }
        }
        throw new AssertionError("no row for " + reason);
    }
}
