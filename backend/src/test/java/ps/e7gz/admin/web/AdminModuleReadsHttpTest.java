package ps.e7gz.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.support.fixtures.Fixtures.aUser;
import static ps.e7gz.support.fixtures.Fixtures.aVenue;
import static ps.e7gz.support.fixtures.Fixtures.aVenueAccount;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;
import static ps.e7gz.support.fixtures.Fixtures.anArea;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ps.e7gz.attendance.internal.AttendanceFlows;
import ps.e7gz.booking.internal.BookingFlows;
import ps.e7gz.booking.internal.BookingFlows.Booking;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.fixtures.Fixtures;

/**
 * E7-99 - the Platform Admin modules that had no backend (arch 09 section 5): Dashboard, Global Search, Global Bookings
 * and No-show Records, on real bookings through the real security chain. Replaces {@code Sprint7StubHttpTest}.
 */
@AutoConfigureMockMvc
class AdminModuleReadsHttpTest extends IntegrationTest {

    private static final String DASHBOARD = "/api/v1/admin/dashboard";
    private static final String SEARCH = "/api/v1/admin/search";
    private static final String BOOKINGS = "/api/v1/admin/bookings";
    private static final String NO_SHOWS = "/api/v1/admin/no-shows";

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens accessTokens;

    @Autowired
    ObjectMapper json;

    @Autowired
    ApplicationContext context;

    private BookingFlows flows;
    private AttendanceFlows attendance;
    private UUID adminId;
    private String admin;
    private CorrelationId.Scope correlation;

    @BeforeEach
    void setUp() {
        correlation = CorrelationId.open(CorrelationId.generate());
        flows = BookingFlows.of(context);
        attendance = AttendanceFlows.of(context);
        adminId = anAdmin().create().id();
        admin = bearer(AuthSubjectType.ADMIN, adminId);
    }

    @AfterEach
    void tearDown() {
        correlation.close();
    }

    // --------------------------------------------------------------------------------------------------- dashboard

    @Test
    void theDashboardCountsTodaysFiguresAndTheOpenWork() throws Exception {
        JsonNode before = read(get(DASHBOARD));

        flows.pending();
        aVenue().active().create();
        aVenue().inactive().create();
        aUser().create();
        Booking walkIn = flows.walkIn();
        JsonNode after = read(get(DASHBOARD));

        assertThat(delta(before, after, "/pendingVenueRequests")).isEqualTo(1);
        assertThat(delta(before, after, "/newCustomersToday")).as("each booking world's customer and one more")
                .isGreaterThanOrEqualTo(2);
        assertThat(delta(before, after, "/activeVenues")).as("each booking world's venue and one more").isEqualTo(3);
        String day = read(get(BOOKINGS + "/" + walkIn.bookingId())).at("/businessDate").asText();
        if (day.equals(after.at("/businessDate").asText())) {       // around midnight its operating day is yesterday's
            assertThat(active(after) - active(before)).isEqualTo(1);
        }
        for (String open : List.of("unacknowledgedAlerts", "openReviewReports", "openDeletionRequests",
                "activeEmergencies", "openOwnerReviews")) {
            assertThat(after.at("/openWork/" + open).isInt()).as(open).isTrue();
        }
    }

    @Test
    void theDashboardCountsAnOpenEmergency() throws Exception {
        Booking booking = flows.pending();
        int before = read(get(DASHBOARD)).at("/openWork/activeEmergencies").asInt();
        flows.resourceEmergencySince(booking, BookingFlows.endAt(booking.bookingId()).minus(Duration.ofHours(3)));
        assertThat(read(get(DASHBOARD)).at("/openWork/activeEmergencies").asInt()).isEqualTo(before + 1);
    }

    // ------------------------------------------------------------------------------------------------------ search

    @Test
    void theSearchFindsABookingByItsIdOnly() throws Exception {
        Booking booking = flows.pending();
        JsonNode found = read(get(SEARCH).param("q", " " + booking.bookingId() + " "));
        assertThat(found.at("/bookings")).hasSize(1);
        assertThat(found.at("/bookings/0/bookingId").asText()).isEqualTo(booking.bookingId().toString());
        assertThat(found.at("/bookings/0/venueName").asText()).isEqualTo(booking.venueName());
        assertThat(found.at("/users")).isEmpty();
        assertThat(found.at("/venues")).isEmpty();
    }

    @Test
    void theSearchFindsUsersAndVenuesBestMatchFirstAndAtMostFive() throws Exception {
        String key = "zq" + UUID.randomUUID().toString().substring(0, 8);
        Fixtures.User exact = aUser().username(key).fullName("Omar Khaled").create();
        for (int i = 0; i < 6; i++) {
            aUser().username("a" + i + key).create();
        }
        UUID byName = aVenue().named(key.toUpperCase()).inArea(anArea().named("Area " + key).create()).create().id();
        aVenue().named("The " + key).create();

        JsonNode found = read(get(SEARCH).param("q", key));
        assertThat(found.at("/users")).hasSize(5);
        assertThat(found.at("/users/0/userId").asText()).isEqualTo(exact.id().toString());
        assertThat(found.at("/venues")).hasSize(2);
        assertThat(found.at("/venues/0/venueId").asText()).isEqualTo(byName.toString());
        assertThat(found.at("/venues/0/areaName").asText()).isEqualTo("Area " + key);

        JsonNode byPhone = read(get(SEARCH).param("q", exact.localPhone()));
        assertThat(byPhone.at("/users")).hasSize(1);
        assertThat(byPhone.at("/users/0/phone").asText()).isEqualTo(exact.phoneE164());
        assertThat(read(get(SEARCH).param("q", "%_")).at("/venues")).as("plain characters").isEmpty();
    }

    // --------------------------------------------------------------------------------------------------- bookings

    @Test
    void theBookingListFiltersSearchesAndPages() throws Exception {
        List<Booking> two = flows.twoPendingOfOneCustomer();
        Booking first = two.get(0);
        flows.accept(first);
        String venue = first.venueId().toString();

        assertThat(ids(get(BOOKINGS).param("venueId", venue))).as("newest start first")
                .containsExactly(two.get(1).bookingId().toString(), first.bookingId().toString());
        assertThat(ids(get(BOOKINGS).param("venueId", venue).param("status", "CONFIRMED").param("source", "ONLINE")))
                .containsExactly(first.bookingId().toString());
        assertThat(ids(get(BOOKINGS).param("venueId", venue).param("source", "MANUAL"))).isEmpty();
        assertThat(ids(get(BOOKINGS).param("venueId", venue).param("activity", "BILLIARDS"))).isEmpty();
        assertThat(ids(get(BOOKINGS).param("areaId", UUID.randomUUID().toString()))).isEmpty();
        assertThat(ids(get(BOOKINGS).param("venueId", venue).param("to", "2020-01-01"))).isEmpty();
        assertThat(ids(get(BOOKINGS).param("q", first.bookingId().toString())))
                .containsExactly(first.bookingId().toString());

        JsonNode detail = read(get(BOOKINGS + "/" + first.bookingId()));
        for (String q : List.of(detail.at("/customer/username").asText().toUpperCase(),
                detail.at("/customer/phone").asText())) {
            assertThat(ids(get(BOOKINGS).param("q", q))).as(q).hasSize(2);
        }
        assertThat(ids(get(BOOKINGS).param("venueId", venue).param("q", first.venueName()))).hasSize(2);

        JsonNode page = read(get(BOOKINGS).param("venueId", venue).param("limit", "1"));
        assertThat(page.at("/items")).hasSize(1);
        JsonNode next = read(get(BOOKINGS).param("venueId", venue).param("limit", "1")
                .param("cursor", page.at("/nextCursor").asText()));
        assertThat(next.at("/items/0/bookingId").asText()).isEqualTo(first.bookingId().toString());
        assertThat(next.at("/nextCursor").isNull()).isTrue();
    }

    @Test
    void aBookingShowsItsFullHistory() throws Exception {
        Booking booking = flows.active(Duration.ofMinutes(5));
        attendance.checkIn(booking.venueAccountId(), booking.bookingId());

        JsonNode detail = read(get(BOOKINGS + "/" + booking.bookingId()));
        assertThat(detail.at("/status").asText()).isEqualTo("ACTIVE");
        assertThat(detail.at("/attendanceResult").isNull()).as("not resolved yet").isTrue();
        assertThat(detail.at("/walkIn").isNull()).isTrue();
        assertThat(detail.at("/resource/id").asText()).isEqualTo(booking.resourceId().toString());
        assertThat(detail.at("/durationMinutes").asInt()).isEqualTo(60);
        assertThat(detail.at("/history")).extracting(h -> h.at("/kind").asText().equals("BOOKING_EVENT")
                ? h.at("/eventType").asText() : h.at("/toStatus").asText())
                .containsExactly("PENDING", "CONFIRMED", "ACTIVE", "CHECK_IN_RECORDED");

        mvc.perform(get(BOOKINGS + "/" + UUID.randomUUID()).header("Authorization", admin))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    // --------------------------------------------------------------------------------------------------- no-shows

    @Test
    void theNoShowRecordsCarryThePenaltyAndTheReversal() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        List<Booking> missed = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Booking booking = customer.nextActive(Duration.ofMinutes(20));
            attendance.noShow(booking.venueAccountId(), booking.bookingId());
            missed.add(booking);
        }
        String user = missed.getFirst().customerId().toString();

        JsonNode list = read(get(NO_SHOWS).param("userId", user)
                .param("venueId", missed.getFirst().venueId().toString()));
        assertThat(list.at("/items")).extracting(i -> i.at("/bookingId").asText()).as("newest first")
                .containsExactlyElementsOf(missed.reversed().stream().map(b -> b.bookingId().toString()).toList());
        JsonNode third = list.at("/items/0");
        assertThat(third.at("/penaltyResult").asText()).as("the third in a row starts a ban").isEqualTo("CREATE");
        assertThat(third.at("/penaltyStage").asInt()).isEqualTo(1);
        assertThat(third.at("/ban/status").asText()).isEqualTo("ACTIVE");
        JsonNode second = list.at("/items/1");
        assertThat(second.at("/consecutiveCount").asInt()).isEqualTo(2);
        assertThat(second.at("/penaltyResult").isNull()).isTrue();
        assertThat(second.at("/ban").isNull()).isTrue();

        attendance.reverseNoShow(adminId, missed.get(1).bookingId(), AttendanceResult.ATTENDANCE_UNCONFIRMED, false,
                "Venue mistake");
        JsonNode after = read(get(NO_SHOWS).param("userId", user));
        assertThat(after.at("/items")).as("a reversed one stays").hasSize(3);
        assertThat(after.at("/items/1/reversed").asBoolean()).isTrue();
        assertThat(after.at("/items/0/reversed").asBoolean()).isFalse();
        assertThat(after.at("/items/0/penaltyStage").asInt()).as("the ban lost its support").isZero();
        assertThat(after.at("/items/0/ban/status").asText()).isEqualTo("CORRECTED");

        JsonNode page = read(get(NO_SHOWS).param("userId", user).param("limit", "2"));
        assertThat(read(get(NO_SHOWS).param("userId", user).param("limit", "2")
                .param("cursor", page.at("/nextCursor").asText())).at("/items/0/bookingId").asText())
                .isEqualTo(missed.getFirst().bookingId().toString());
        assertThat(read(get(NO_SHOWS).param("userId", user).param("to", "2020-01-01")).at("/items")).isEmpty();
    }

    // --------------------------------------------------------------------------------------- audiences and parameters

    @Test
    void theOtherAudiencesAndBadParametersAreRefused() throws Exception {
        String customer = bearer(AuthSubjectType.CUSTOMER, aUser().create().id());
        String venue = bearer(AuthSubjectType.VENUE, aVenueAccount().create().id());
        for (String path : List.of(DASHBOARD, SEARCH + "?q=omar", BOOKINGS, NO_SHOWS)) {
            for (String token : List.of(customer, venue)) {
                mvc.perform(get(path).header("Authorization", token)).andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
            }
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        for (String path : List.of(SEARCH, SEARCH + "?q=a", SEARCH + "?q=a ", BOOKINGS + "?status=NOT_A_STATUS",
                BOOKINGS + "?limit=0", BOOKINGS + "?cursor=nope", BOOKINGS + "?from=2026-12-02&to=2026-12-01",
                NO_SHOWS + "?limit=101", NO_SHOWS + "?cursor=nope", NO_SHOWS + "?from=2026-12-02&to=2026-12-01")) {
            mvc.perform(get(path).header("Authorization", admin)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request.header("Authorization", admin)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).at("/data");
    }

    private List<String> ids(MockHttpServletRequestBuilder request) throws Exception {
        List<String> ids = new ArrayList<>();
        read(request).at("/items").forEach(item -> ids.add(item.at("/bookingId").asText()));
        return ids;
    }

    private static int delta(JsonNode before, JsonNode after, String pointer) {
        return after.at(pointer).asInt() - before.at(pointer).asInt();
    }

    private static int active(JsonNode dashboard) {
        for (JsonNode row : dashboard.at("/bookingsToday")) {
            if (row.at("/status").asText().equals("ACTIVE")) {
                return row.at("/count").asInt();
            }
        }
        return 0;
    }

    private String bearer(AuthSubjectType type, UUID id) {
        return "Bearer " + accessTokens.issue(type, id);
    }
}
