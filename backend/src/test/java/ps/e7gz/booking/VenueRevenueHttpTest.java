package ps.e7gz.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static ps.e7gz.support.fixtures.Fixtures.aUser;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;
import static ps.e7gz.support.reports.ReportSeed.booking;
import static ps.e7gz.support.reports.ReportSeed.tournament;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-104 - {@code GET /api/v1/venue/revenue} (FR-VEN-36, FR-AUD-08/09, FR-TRN-30; arch 09 §4.1; the E7-39 carry-forward,
 * PO decision 6 Oct 2026; D10-D11 of PO-DECISIONS-E7-104): a seeded May 2049 gives exactly the hand-computed figures.
 * Only COMPLETED bookings (their venue price, never the Booking Fee) and COMPLETED tournaments (their stored venue cost)
 * count, on their stored business date.
 *
 * <p>The venue, May: online PlayStation 60 min x 100.00 = 100.00; manual PlayStation 90 min x 85.50 = 128.25; online
 * billiards 120 min x 40.00 = 80.00; manual billiards 60 min x 33.33 = 33.33 (31 May); COMPLETED tournaments
 * PlayStation 250.00 and billiards 120.50. Counting nothing: CANCELLED, NO_SHOW, CONFIRMED and ACTIVE bookings, a
 * CANCELLED and an ACTIVE tournament, a COMPLETED booking on 1 June, and another venue's.
 */
@AutoConfigureMockMvc
class VenueRevenueHttpTest extends IntegrationTest {

    private static final String REVENUE = "/api/v1/venue/revenue";
    private static final String MAY = "?from=2049-05-01&to=2049-05-31";

    private static ReportSeed.Venue venue;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccessTokens accessTokens;

    String venueToken;

    @BeforeEach
    void seed() {
        if (venue == null) {
            venue = ReportSeed.venue("Revenue Venue");
            booking(venue, Activity.PLAYSTATION, "ONLINE", "COMPLETED", null, "2049-05-01", 60, "100.00");
            booking(venue, Activity.PLAYSTATION, "MANUAL", "COMPLETED", null, "2049-05-02", 90, "85.50");
            booking(venue, Activity.BILLIARDS, "ONLINE", "COMPLETED", null, "2049-05-03", 120, "40.00");
            booking(venue, Activity.BILLIARDS, "MANUAL", "COMPLETED", null, "2049-05-31", 60, "33.33");
            booking(venue, Activity.PLAYSTATION, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2049-05-04", 60,
                    "300.00");
            booking(venue, Activity.PLAYSTATION, "ONLINE", "NO_SHOW", null, "2049-05-05", 60, "300.00");
            booking(venue, Activity.PLAYSTATION, "ONLINE", "CONFIRMED", null, "2049-05-06", 60, "300.00");
            booking(venue, Activity.BILLIARDS, "MANUAL", "ACTIVE", null, "2049-05-07", 60, "300.00");
            booking(venue, Activity.PLAYSTATION, "ONLINE", "COMPLETED", null, "2049-06-01", 60, "500.00");
            tournament(venue, Activity.PLAYSTATION, "COMPLETED", "250.00", "2049-05-10");
            tournament(venue, Activity.BILLIARDS, "COMPLETED", "120.50", "2049-05-11");
            tournament(venue, Activity.PLAYSTATION, "CANCELLED", "999.00", "2049-05-12");
            tournament(venue, Activity.PLAYSTATION, "ACTIVE", "999.00", "2049-05-13");
            ReportSeed.Venue other = ReportSeed.venue("Revenue Other");
            booking(other, Activity.PLAYSTATION, "ONLINE", "COMPLETED", null, "2049-05-01", 60, "1000.00");
            tournament(other, Activity.PLAYSTATION, "COMPLETED", "1000.00", "2049-05-10");
        }
        venueToken = accessTokens.issue(AuthSubjectType.VENUE, venue.account());
    }

    @Test
    void mayIsOnlineManualAndTournamentRevenueOfCompletedOnesOnly() throws Exception {
        JsonNode data = revenue(MAY);

        assertThat(data.path("from").asText()).isEqualTo("2049-05-01");
        assertThat(data.path("to").asText()).isEqualTo("2049-05-31");
        assertThat(figures(data)).isEqualTo("712.08 180.00 161.58 370.50");
        assertThat(data.path("byActivity").isNull()).as("no breakdown asked for").isTrue();
    }

    @Test
    void theActivityBreakdownListsEachActivityWithRevenueInTheEnumOrder() throws Exception {
        JsonNode data = revenue(MAY + "&breakdown=activity");

        assertThat(figures(data)).isEqualTo("712.08 180.00 161.58 370.50");
        List<String> rows = new ArrayList<>();
        data.path("byActivity").forEach(row -> rows.add(row.path("activity").asText() + " " + figures(row)));
        assertThat(rows).containsExactly("PLAYSTATION 478.25 100.00 128.25 250.00",
                "BILLIARDS 233.83 80.00 33.33 120.50");
    }

    @Test
    void oneBusinessDateAndAnEmptyRange() throws Exception {
        assertThat(figures(revenue("?from=2049-05-02&to=2049-05-02"))).isEqualTo("128.25 0.00 128.25 0.00");
        JsonNode empty = revenue("?from=2049-08-01&to=2049-08-31&breakdown=activity");
        assertThat(figures(empty)).isEqualTo("0.00 0.00 0.00 0.00");
        assertThat(empty.path("byActivity")).isEmpty();
    }

    @Test
    void noPaymentMethodNoCashCardSplitNoReconciliation() throws Exception {
        JsonNode data = revenue(MAY + "&breakdown=activity");

        List<String> fields = new ArrayList<>();
        data.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("from", "to", "total", "online", "manual", "tournament",
                "byActivity");
        assertThat(data.path("total").path("amount").isTextual()).isTrue();
        assertThat(data.path("total").path("currency").asText()).isEqualTo("EGP");
    }

    @Test
    void aBadRequestIsValidationFailedOnItsField() throws Exception {
        assertField(call(MAY + "&breakdown=room", venueToken), "breakdown");
        assertField(call("?from=2049-05-02&to=2049-05-01", venueToken), "to");
        assertField(call("?from=2049-01-01&to=2050-01-02", venueToken), "to");
        assertField(call("?to=2049-05-01", venueToken), "from");
    }

    @Test
    void onlyTheVenueReadsItsRevenue() throws Exception {
        String admin = accessTokens.issue(AuthSubjectType.ADMIN, anAdmin().create().id());
        String customer = accessTokens.issue(AuthSubjectType.CUSTOMER, aUser().verified().create().id());

        assertThat(call(MAY, admin).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(MAY, customer).getResponse().getStatus()).isEqualTo(403);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private JsonNode revenue(String query) throws Exception {
        MvcResult result = call(query, venueToken);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private MvcResult call(String query, String token) throws Exception {
        return mvc.perform(get(REVENUE + query).header("Authorization", "Bearer " + token)).andReturn();
    }

    private void assertField(MvcResult result, String field) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode error = json.readTree(result.getResponse().getContentAsString()).path("error");
        assertThat(error.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.path("field").asText()).isEqualTo(field);
    }

    /** total online manual tournament. */
    private static String figures(JsonNode node) {
        return node.path("total").path("amount").asText() + " " + node.path("online").path("amount").asText() + " "
                + node.path("manual").path("amount").asText() + " "
                + node.path("tournament").path("amount").asText();
    }
}
