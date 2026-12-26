package ps.e7gz.booking.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.booking.internal.VenueAnswerDb.OWNER;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ps.e7gz.attendance.internal.AttendanceFlows;
import ps.e7gz.booking.internal.BookingFlows.Booking;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.fixtures.Fixtures;

/**
 * E7-99 - the Platform Admin's three booking remediations through the real security chain, idempotency and database
 * (FRS sections 2.1, 2.6 and 2.10; PO decision 2 Dec 2026): from every non-terminal state, online and manual, each ends
 * the booking with its one reason, frees what it held, records the audited fee decision and tells nobody by itself.
 */
@AutoConfigureMockMvc
class AdminBookingRemediationHttpTest extends IntegrationTest {

    private static final String REASON = "{\"reason\":\"  Venue confirmed a double sale  \"}";

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens accessTokens;

    @Autowired
    ApplicationContext context;

    private BookingFlows flows;
    private AttendanceFlows attendance;
    private UUID adminId;
    private CorrelationId.Scope correlation;

    @BeforeEach
    void setUp() {
        correlation = CorrelationId.open(CorrelationId.generate());
        flows = BookingFlows.of(context);
        attendance = AttendanceFlows.of(context);
        adminId = Fixtures.anAdmin().create().id();
    }

    @AfterEach
    void tearDown() {
        correlation.close();
    }

    // --------------------------------------------------------------------------------------------------- cancel

    @Test
    void aConfirmedBookingIsCancelledWithEveryEffect() throws Exception {
        Booking booking = flows.pending();
        flows.accept(booking);

        call(booking, "cancel", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.terminalReason").value("ADMIN_CANCELLED"))
                .andExpect(jsonPath("$.data.feeTreatment").value("FULL_REFUND"))
                .andExpect(jsonPath("$.data.customer.userId").value(booking.customerId().toString()))
                .andExpect(jsonPath("$.data.history[2].fromStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.history[2].terminalReason").value("ADMIN_CANCELLED"));

        assertEnded(booking, "CONFIRMED", "ADMIN_CANCELLED");
        assertThat(audit(booking)).containsExactly("ADMIN_CANCELLED_BOOKING ADMIN " + adminId
                + " CONFIRMED CANCELLED Venue confirmed a double sale");
        assertThat(refund(booking)).containsExactly("FULL_REFUND ADMIN_CANCELLED true");
        assertThat(VenueAnswerDb.job(VenueAnswerDb.bookingStart(booking.bookingId())).orElseThrow().status())
                .isEqualTo("SUPERSEDED");
        assertThat(count("trust.trust_event WHERE booking_id = :id", booking)).as("no penalty").isZero();
    }

    @Test
    void aPendingRequestIsCancelledAndItsResponseTimerWithdrawn() throws Exception {
        Booking booking = flows.pending();

        call(booking, "cancel", REASON).andExpect(status().isOk());

        assertEnded(booking, "PENDING", "ADMIN_CANCELLED");
        assertThat(VenueAnswerDb.job(VenueAnswerDb.t1(booking.bookingId())).orElseThrow().status())
                .isEqualTo("SUPERSEDED");
    }

    @Test
    void anEmergencyPausedRequestIsCancelledAndItsPauseEnded() throws Exception {
        Booking booking = flows.pending();
        VenueAnswerDb.paused(booking.bookingId());

        call(booking, "cancel", REASON).andExpect(status().isOk());

        assertEnded(booking, "PENDING", "ADMIN_CANCELLED");
        assertThat(VenueAnswerDb.responsePaused(booking.bookingId())).isFalse();
    }

    @Test
    void anExpiredRequestIsCancelledAndItsResolutionWithdrawn() throws Exception {
        Booking booking = flows.pending();
        flows.expire(booking);

        call(booking, "cancel", REASON).andExpect(status().isOk());

        assertEnded(booking, "VENUE_RESPONSE_EXPIRED", "ADMIN_CANCELLED");
        assertThat(VenueAnswerDb.job(BookingFlows.expiredResolutionKey(booking.bookingId())).orElseThrow().status())
                .isEqualTo("SUPERSEDED");
    }

    @Test
    void aLateConfirmationIsClosedWithItsBooking() throws Exception {
        Booking booking = flows.lateConfirmed();

        call(booking, "cancel", REASON).andExpect(status().isOk());

        assertEnded(booking, "AWAITING_CUSTOMER_CONFIRMATION", "ADMIN_CANCELLED");
        assertThat(VenueAnswerDb.job(BookingFlows.lateConfirmExpiryKey(booking.bookingId())).orElseThrow().status())
                .isEqualTo("SUPERSEDED");
    }

    @Test
    void aManualBookingIsCancelledWithoutAFeeDecision() throws Exception {
        Booking booking = flows.manualConfirmed();

        call(booking, "cancel", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer").isEmpty())
                .andExpect(jsonPath("$.data.walkIn").isNotEmpty());

        assertEnded(booking, "CONFIRMED", "ADMIN_CANCELLED");
        assertThat(refund(booking)).isEmpty();
        assertThat(VenueAnswerDb.events(IntegrationEvents.BOOKING_CANCELLED, booking.bookingId())).singleElement()
                .satisfies(payload -> assertThat(payload).contains("\"source\": \"MANUAL\""));
    }

    // --------------------------------------------------------------------------------------------- terminate-active

    @Test
    void aCheckedInSessionIsEndedAsAttendedInterrupted() throws Exception {
        Booking booking = flows.active(Duration.ofMinutes(5));
        attendance.checkIn(booking.venueAccountId(), booking.bookingId());

        call(booking, "terminate-active", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.terminalReason").value("ADMIN_CANCELLED"))
                .andExpect(jsonPath("$.data.attendanceResult").value("ATTENDED_INTERRUPTED"));

        assertEnded(booking, "ACTIVE", "ADMIN_CANCELLED");
        assertThat(audit(booking)).containsExactly("ADMIN_TERMINATED_ACTIVE_BOOKING ADMIN " + adminId
                + " ACTIVE CANCELLED Venue confirmed a double sale");
        assertThat(count("trust.trust_event WHERE booking_id = :id AND event_type = 'BOOKING_ATTENDED_INTERRUPTED'",
                booking)).isEqualTo(1);
        assertThat(OWNER.sql("SELECT count(*) FROM loyalty.points_transaction WHERE booking_id = :id")
                .param("id", booking.bookingId()).query(Long.class).single()).as("no points (FR-TRS-11)").isZero();
    }

    @Test
    void anUnattendedSessionAndAWalkInResolveFromTheirEvidence() throws Exception {
        call(flows.active(Duration.ofMinutes(5)), "terminate-active", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attendanceResult").value("NOT_APPLICABLE"));

        Booking late = flows.active(Duration.ofMinutes(20));
        attendance.latePresent(late.venueAccountId(), late.bookingId());
        call(late, "terminate-active", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attendanceResult").value("ATTENDANCE_UNCONFIRMED"));

        call(flows.walkIn(), "terminate-active", REASON).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attendanceResult").value("NOT_APPLICABLE"));
    }

    // ------------------------------------------------------------------------------------------------------ correct

    @Test
    void aCorrectionRecordsWhetherAServiceFailureWasEstablished() throws Exception {
        Booking without = flows.pending();
        call(without, "correct", correction(false)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.terminalReason").value("ADMIN_CORRECTION"));
        assertEnded(without, "PENDING", "ADMIN_CORRECTION");
        assertThat(refund(without)).containsExactly("FULL_REFUND ADMIN_CORRECTION false");
        assertThat(OWNER.sql("SELECT payload ->> 'serviceFailure' FROM audit.audit_event WHERE subject_id = :id"
                        + " AND action = 'ADMIN_CORRECTED_BOOKING'")
                .param("id", without.bookingId()).query(String.class).single()).isEqualTo("false");

        Booking active = flows.active(Duration.ofMinutes(5));
        attendance.checkIn(active.venueAccountId(), active.bookingId());
        call(active, "correct", correction(true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attendanceResult").value("ATTENDED_INTERRUPTED"));
        assertEnded(active, "ACTIVE", "ADMIN_CORRECTION");
        assertThat(refund(active)).containsExactly("FULL_REFUND ADMIN_CORRECTION true");
    }

    // ----------------------------------------------------------------------------------------------------- refusals

    @Test
    void eachActionRefusesTheStatesThatAreNotItsOwn() throws Exception {
        Booking confirmed = flows.pending();
        flows.accept(confirmed);
        refused(confirmed, "terminate-active", REASON);
        assertThat(VenueAnswerDb.booking(confirmed.bookingId()).status()).isEqualTo("CONFIRMED");

        Booking active = flows.active(Duration.ofMinutes(5));
        refused(active, "cancel", REASON);

        Booking over = flows.pastItsEnd(flows.active(Duration.ofMinutes(5)), Duration.ofMinutes(1));
        refused(over, "terminate-active", REASON);
        refused(over, "correct", correction(true));
        assertThat(VenueAnswerDb.booking(over.bookingId()).status()).as("left to its completion").isEqualTo("ACTIVE");

        call(confirmed, "cancel", REASON).andExpect(status().isOk());
        refused(confirmed, "cancel", REASON);
        refused(confirmed, "correct", correction(true));
        assertThat(audit(confirmed)).hasSize(1);
    }

    @Test
    void theSameKeyReplaysAndAnotherBodyIsRefused() throws Exception {
        Booking booking = flows.pending();
        String key = UUID.randomUUID().toString();

        for (int i = 0; i < 2; i++) {
            mvc.perform(request(booking.bookingId(), "cancel", REASON).header(OpenApiConfig.IDEMPOTENCY_KEY, key))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"));
        }
        assertThat(audit(booking)).hasSize(1);

        VenueAnswerDb.withoutTriggers(jdbc -> jdbc.sql(
                "UPDATE iam.user_account SET anonymised_at = clock_timestamp(), full_name = '', email = '',"
                        + " password_hash = '', phone_e164 = 'anonymised:' || id WHERE id = :id")
                .param("id", booking.customerId()).update());
        mvc.perform(request(booking.bookingId(), "cancel", REASON).header(OpenApiConfig.IDEMPOTENCY_KEY, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer.phone").doesNotExist());       // arch 10 section 5.1

        mvc.perform(request(booking.bookingId(), "cancel", "{\"reason\":\"Another\"}")
                        .header(OpenApiConfig.IDEMPOTENCY_KEY, key))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void anUnknownBookingAMissingFieldOrKeyAndAnotherAudienceAreRefused() throws Exception {
        UUID unknown = UUID.randomUUID();
        for (String route : List.of("cancel", "terminate-active")) {
            mvc.perform(withKey(request(unknown, route, REASON))).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
            mvc.perform(withKey(request(unknown, route, "{\"reason\":\" \"}"))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.field").value("reason"));
            // ADR-015: the three remediation writes require the key (PO decision 2 Dec 2026)
            mvc.perform(request(unknown, route, REASON)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
        mvc.perform(withKey(request(unknown, "correct", REASON))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.field").value("serviceFailure"));
        Booking booking = flows.pending();
        mvc.perform(withKey(post(path(booking.bookingId(), "cancel")).contentType(MediaType.APPLICATION_JSON)
                        .content(REASON).header("Authorization",
                                "Bearer " + accessTokens.issue(AuthSubjectType.VENUE, booking.venueAccountId()))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    // ------------------------------------------------------------------------------------------------------ helpers

    private void assertEnded(Booking booking, String from, String reason) {
        UUID id = booking.bookingId();
        VenueAnswerDb.BookingRow stored = VenueAnswerDb.booking(id);
        assertThat(stored.status()).isEqualTo("CANCELLED");
        assertThat(stored.terminalReason()).isEqualTo(reason);
        assertThat(stored.counted()).as("the commitment slot is free again").isFalse();
        assertThat(VenueAnswerDb.history(id).getLast()).satisfies(h -> {
            assertThat(h.fromStatus()).isEqualTo(from);
            assertThat(h.terminalReason()).isEqualTo(reason);
            assertThat(h.actorType()).isEqualTo("ADMIN");
            assertThat(h.actorId()).isEqualTo(adminId);
            assertThat(h.occurredAt()).isEqualTo(stored.terminalAt());
        });
        assertThat(OWNER.sql("SELECT count(*) FROM inventory.resource_reservation WHERE resource_id = :room AND active_flag")
                .param("room", booking.resourceId()).query(Long.class).single()).as("the room is free").isZero();
        assertThat(VenueAnswerDb.events(IntegrationEvents.BOOKING_CANCELLED, id)).singleElement()
                .satisfies(payload -> assertThat(payload).contains("\"terminalReason\": \"" + reason + "\""));
    }

    private static List<String> audit(Booking booking) {
        return OWNER.sql("""
                        SELECT concat_ws(' ', action, actor_type, actor_id, previous_state, new_state, reason)
                          FROM audit.audit_event WHERE subject_id = :id AND action LIKE 'ADMIN\\_%BOOKING'""")
                .param("id", booking.bookingId()).query(String.class).list();
    }

    /** The decision with the service-loss assessment it rests on. */
    private static List<String> refund(Booking booking) {
        return OWNER.sql("""
                        SELECT concat_ws(' ', r.treatment, r.terminal_reason,
                                         CASE WHEN a.action LIKE '%NOT\\_ESTABLISHED%' THEN 'false' ELSE 'true' END)
                          FROM loyalty.booking_fee_refund r
                          JOIN audit.audit_event a ON a.id = r.service_loss_audit_id
                         WHERE r.booking_id = :id""")
                .param("id", booking.bookingId()).query(String.class).list();
    }

    private static long count(String fromWhere, Booking booking) {
        return VenueAnswerDb.count(fromWhere, booking.bookingId());
    }

    private void refused(Booking booking, String route, String body) throws Exception {
        call(booking, route, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ADMIN_ACTION_NOT_ALLOWED"));
    }

    private static String correction(boolean serviceFailure) {
        return "{\"reason\":\"Room was unusable\",\"serviceFailure\":" + serviceFailure + "}";
    }

    private ResultActions call(Booking booking, String route, String body) throws Exception {
        return mvc.perform(withKey(request(booking.bookingId(), route, body)));
    }

    private MockHttpServletRequestBuilder request(UUID bookingId, String route, String body) {
        return post(path(bookingId, route)).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("Authorization", "Bearer " + accessTokens.issue(AuthSubjectType.ADMIN, adminId));
    }

    private static MockHttpServletRequestBuilder withKey(MockHttpServletRequestBuilder request) {
        return request.header(OpenApiConfig.IDEMPOTENCY_KEY, UUID.randomUUID().toString());
    }

    private static String path(UUID bookingId, String route) {
        return "/api/v1/admin/bookings/" + bookingId + "/" + route;
    }
}
