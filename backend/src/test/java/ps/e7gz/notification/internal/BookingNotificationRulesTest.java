package ps.e7gz.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.OutboxEvent;
import ps.e7gz.messaging.api.PermanentDeliveryFailure;
import ps.e7gz.notification.internal.BookingNotificationRules.Plan;
import ps.e7gz.notification.internal.BookingNotificationRules.Recipient;
import ps.e7gz.notification.internal.BookingNotificationRules.Reminder;
import ps.e7gz.notification.internal.BookingNotificationRules.Send;
import ps.e7gz.notification.internal.NotificationTemplates.Language;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.RepoFiles;

/**
 * E7-55: the event-to-notification rules and the copy rules of arch 08 section 4.5, checked against the database's
 * notification catalogue and the shipped push copy.
 */
class BookingNotificationRulesTest extends IntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    DataSource appDataSource;

    // ---------------------------------------------------------------------------------------------- the mapping

    @Test
    void eachEventMapsToItsCodes() {
        assertThat(plan(IntegrationEvents.BOOKING_CREATED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "BOOKING_CREATED"), new Send(Recipient.VENUE, "VENUE_NEW_BOOKING_REQUEST")),
                Optional.of(Reminder.VENUE_PENDING_REQUEST_EXPIRING)));
        assertThat(plan(IntegrationEvents.BOOKING_CONFIRMED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "BOOKING_CONFIRMED")), Optional.of(Reminder.BOOKING_STARTS_SOON)));
        assertThat(codes(IntegrationEvents.BOOKING_REJECTED, Map.of("terminalReason", "VENUE_REJECTED")))
                .containsExactly("CUSTOMER BOOKING_REJECTED");
        assertThat(codes(IntegrationEvents.BOOKING_REJECTED, Map.of("terminalReason", "REJECTED_AFTER_EXPIRY")))
                .containsExactly("CUSTOMER REJECTED_AFTER_EXPIRY");
        assertThat(codes(IntegrationEvents.VENUE_RESPONSE_EXPIRED, Map.of()))
                .containsExactly("CUSTOMER VENUE_RESPONSE_EXPIRED");
        assertThat(codes(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "CUSTOMER_CANCELLED")))
                .containsExactly("CUSTOMER BOOKING_CANCELLED");
        // E7-113: the customer only, one per booking, and no reminder
        assertThat(plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "VENUE_OPENING_HOURS_CHANGED")))
                .isEqualTo(new Plan(List.of(new Send(Recipient.CUSTOMER, "VENUE_OPENING_HOURS_CHANGED")),
                        Optional.empty()));
        // ... and the two other start-time reasons (Spec v5 section 31.3; delayed-start no-show, Amr Heiba 17 Oct 2026)
        // (E7-80: without a cause; an integrity error has its own code, OperationalCancellationRulesTest)
        for (String operational : List.of("VENUE_EMERGENCY_CLOSURE", "RESOURCE_EMERGENCY_OUTAGE",
                "RESOURCE_OWNER_REVIEW_REQUIRED", "VENUE_CLOSURE")) {
            assertThat(codes(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", operational)))
                    .as(operational).containsExactly("CUSTOMER BOOKING_AUTO_CANCELLED",
                            "VENUE VENUE_BOOKING_AUTO_CANCELLED");
        }
        // E7-71: a Ban cascade's cancellation - §52.2 "Booking cancelled due to Ban" and §52.5 "Booking Auto Cancelled"
        assertThat(plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "USER_BANNED")))
                .isEqualTo(new Plan(List.of(new Send(Recipient.CUSTOMER, "BOOKING_CANCELLED_BAN"),
                        new Send(Recipient.VENUE, "VENUE_BOOKING_AUTO_CANCELLED")), Optional.empty()));
        // E7-127 (PCR-016 item 4): a deleted account's cancellation tells the Venue as a Ban's does, and nobody else
        assertThat(plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "ACCOUNT_DELETED")))
                .isEqualTo(new Plan(List.of(new Send(Recipient.VENUE, "VENUE_BOOKING_AUTO_CANCELLED")),
                        Optional.empty()));
    }

    private static final List<String> CAUSES = List.of(IntegrationEvents.CAUSE_CASCADE,
            IntegrationEvents.CAUSE_START_TIME, IntegrationEvents.CAUSE_ACCEPT, IntegrationEvents.CAUSE_EXPIRED_REQUEST);

    /**
     * E7-58: the five canonical Late Confirm events (D2) make six notifications - LateConfirmTimedOut one for each
     * side - and none starts a reminder: a late-confirmed booking gets no BOOKING_STARTS_SOON (PO decision 13 Oct 2026).
     */
    @Test
    void eachLateConfirmEventMapsToItsCodesAndArmsNoReminder() {
        assertThat(plan(IntegrationEvents.LATE_CONFIRM_INITIATED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "LATE_CONFIRMATION_RECEIVED")), Optional.empty()));
        assertThat(plan(IntegrationEvents.LATE_CONFIRM_WARNING_DUE, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "LATE_CONFIRMATION_EXPIRING")), Optional.empty()));
        assertThat(plan(IntegrationEvents.LATE_CONFIRM_ACCEPTED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.VENUE, "VENUE_LATE_CONFIRM_ACCEPTED")), Optional.empty()));
        assertThat(plan(IntegrationEvents.LATE_CONFIRM_DECLINED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.VENUE, "VENUE_LATE_CONFIRM_DECLINED")), Optional.empty()));
        assertThat(plan(IntegrationEvents.LATE_CONFIRM_TIMED_OUT, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "CUSTOMER_CONFIRMATION_EXPIRED"),
                new Send(Recipient.VENUE, "VENUE_CUSTOMER_CONFIRMATION_EXPIRED")), Optional.empty()));
    }

    /**
     * E7-59, Spec v5 section 52.2: "Check-in Recorded" and "No-show Recorded" to the customer only; Mark Present - Late
     * sends nothing (its customer outcome is the attendance-unconfirmed completion, E7-61).
     */
    @Test
    void eachAttendanceEventMapsToItsCustomerCodeAndArmsNoReminder() {
        assertThat(plan(IntegrationEvents.CHECK_IN_RECORDED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "CHECK_IN_RECORDED")), Optional.empty()));
        assertThat(plan(IntegrationEvents.NO_SHOW_RECORDED, Map.of())).isEqualTo(new Plan(List.of(
                new Send(Recipient.CUSTOMER, "NO_SHOW_RECORDED")), Optional.empty()));
        assertThat(plan(IntegrationEvents.LATE_PRESENT_RECORDED, Map.of()).isEmpty()).isTrue();
        assertThat(BookingNotificationRules.eventTypes()).doesNotContain("BookingNoShowRecorded");
    }

    /**
     * E7-61, Spec v5 section 52.2 and FR-NTF-05: "Attendance-Unconfirmed Completion" to the customer only, from the
     * AttendanceResolved of an ATTENDANCE_UNCONFIRMED completion; an ATTENDED or a Manual Booking's completion sends
     * nothing (the points notification is E7-66's), BookingCompleted never does, and an AttendanceResolved without its
     * result is a producer defect.
     */
    @Test
    void theCompletionEventsMapToTheUnconfirmedCustomerCodeOnly() {
        assertThat(plan(IntegrationEvents.ATTENDANCE_RESOLVED, Map.of("attendanceResult", "ATTENDANCE_UNCONFIRMED")))
                .isEqualTo(new Plan(List.of(new Send(Recipient.CUSTOMER, "ATTENDANCE_UNCONFIRMED_COMPLETION")),
                        Optional.empty()));
        assertThat(plan(IntegrationEvents.ATTENDANCE_RESOLVED, Map.of("attendanceResult", "ATTENDED")).isEmpty())
                .isTrue();
        assertThat(plan(IntegrationEvents.ATTENDANCE_RESOLVED,
                Map.of("attendanceResult", "NOT_APPLICABLE", "source", "MANUAL")).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_COMPLETED, Map.of()).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_COMPLETED, Map.of("source", "MANUAL")).isEmpty()).isTrue();
        assertThatThrownBy(() -> plan(IntegrationEvents.ATTENDANCE_RESOLVED, Map.of()))
                .isInstanceOf(PermanentDeliveryFailure.class);
    }

    /**
     * E7-61's AttendanceResolved contract: a completion resolves ATTENDED or ATTENDANCE_UNCONFIRMED for an Online
     * Booking and NOT_APPLICABLE for a Manual one (arch 07 section 7.3 rules 1, 2 and 5), and an Online event carries no
     * {@code source}. Any other result, result/source pair or source is a producer defect - never a silent Plan.NONE.
     */
    @Test
    void anAttendanceResolvedOutsideTheCompletionContractIsAProducerDefect() {
        List<Map<String, Object>> malformed = List.of(
                Map.of("attendanceResult", "NOT_APPLICABLE"),
                Map.of("attendanceResult", "ABSENT_NO_SHOW"),
                Map.of("attendanceResult", "ATTENDED_INTERRUPTED"),
                Map.of("attendanceResult", "NOPE"),
                Map.of("attendanceResult", "ATTENDED", "source", "MANUAL"),
                Map.of("attendanceResult", "ATTENDANCE_UNCONFIRMED", "source", "MANUAL"),
                Map.of("attendanceResult", "ABSENT_NO_SHOW", "source", "MANUAL"),
                Map.of("attendanceResult", "ATTENDANCE_UNCONFIRMED", "source", "ONLINE"),
                Map.of("attendanceResult", "NOT_APPLICABLE", "source", "WALK_IN"),
                Map.of("attendanceResult", 1));
        for (Map<String, Object> payload : malformed) {
            assertThatThrownBy(() -> plan(IntegrationEvents.ATTENDANCE_RESOLVED, payload)).as(payload.toString())
                    .isInstanceOf(PermanentDeliveryFailure.class);
        }
    }

    /**
     * The six booking rules of E7-55, the five Late Confirm ones (E7-58), the three attendance ones (E7-59), the two
     * completion ones (E7-61), the Admin attendance one (E7-70), the Late Confirm pause (E7-83) and the disabled
     * venue's ACTIVE session (E7-78): nineteen, and nothing else.
     */
    @Test
    void twentyEventsHaveARule() {
        assertThat(BookingNotificationRules.eventTypes()).containsExactlyInAnyOrder(
                IntegrationEvents.BOOKING_CREATED, IntegrationEvents.BOOKING_CONFIRMED,
                IntegrationEvents.BOOKING_REJECTED, IntegrationEvents.VENUE_RESPONSE_EXPIRED,
                IntegrationEvents.BOOKING_CANCELLED, IntegrationEvents.BOOKING_STARTED,
                IntegrationEvents.LATE_CONFIRM_INITIATED, IntegrationEvents.LATE_CONFIRM_WARNING_DUE,
                IntegrationEvents.LATE_CONFIRM_ACCEPTED, IntegrationEvents.LATE_CONFIRM_DECLINED,
                IntegrationEvents.LATE_CONFIRM_TIMED_OUT, IntegrationEvents.CHECK_IN_RECORDED,
                IntegrationEvents.LATE_PRESENT_RECORDED, IntegrationEvents.NO_SHOW_RECORDED,
                IntegrationEvents.BOOKING_COMPLETED, IntegrationEvents.ATTENDANCE_RESOLVED,
                IntegrationEvents.ATTENDANCE_CORRECTED, IntegrationEvents.TIMER_PAUSED,
                IntegrationEvents.TIMER_RESUMED, IntegrationEvents.ACTIVE_SESSION_ATTENDANCE_RECORDING_AFFECTED);
    }

    /**
     * E7-78 (PO decisions E1 and E2, 19 Nov 2026): an expiry caused by a Venue Account disable tells no one, an ordinary
     * one still tells the customer, and a disable overlapping an ACTIVE booking tells its customer.
     */
    @Test
    void aDisableCausedExpiryTellsNoOneAndAnAffectedActiveSessionTellsTheCustomer() {
        assertThat(codes(IntegrationEvents.VENUE_RESPONSE_EXPIRED,
                Map.of(IntegrationEvents.INTERRUPTED_BY_ACCOUNT_DISABLE, true))).isEmpty();
        assertThat(codes(IntegrationEvents.VENUE_RESPONSE_EXPIRED, Map.of()))
                .containsExactly("CUSTOMER VENUE_RESPONSE_EXPIRED");
        assertThat(codes(IntegrationEvents.ACTIVE_SESSION_ATTENDANCE_RECORDING_AFFECTED, Map.of()))
                .containsExactly("CUSTOMER ACTIVE_SESSION_ATTENDANCE_RECORDING_AFFECTED");
    }

    /** E7-83 (FR-OPS-41, PCR-008): a paused Late Confirm countdown tells the customer; a paused response timer no one. */
    @Test
    void aPausedLateConfirmTellsTheCustomerAndAPausedResponseTimerNobody() {
        assertThat(codes(IntegrationEvents.TIMER_PAUSED, Map.of("pauseKind", "LATE_CONFIRM")))
                .containsExactly("CUSTOMER LATE_CONFIRMATION_PAUSED");
        assertThat(codes(IntegrationEvents.TIMER_PAUSED, Map.of("pauseKind", "VENUE_RESPONSE"))).isEmpty();
        // E7-80 (FR-OPS-34): the paused response timer pauses the venue's reminder; its resume re-arms it, telling no one
        assertThat(plan(IntegrationEvents.TIMER_PAUSED, Map.of("pauseKind", "VENUE_RESPONSE")).reminder())
                .contains(Reminder.PAUSE_VENUE_PENDING_REQUEST_EXPIRING);
        assertThat(plan(IntegrationEvents.TIMER_RESUMED, Map.of("pauseKind", "VENUE_RESPONSE")))
                .isEqualTo(new Plan(List.of(), Optional.of(Reminder.REARM_VENUE_PENDING_REQUEST_EXPIRING)));
        assertThat(plan(IntegrationEvents.TIMER_RESUMED, Map.of("pauseKind", "LATE_CONFIRM"))).isEqualTo(Plan.NONE);
    }

    /**
     * E7-70, Spec v5 section 52.2: an Admin no-show reversal is "No-show Reversed" and an Admin correction "Check-in
     * Reversed / Attendance Corrected", to the customer only, whatever the chosen result; an unknown correction is a
     * producer defect, never a guess.
     */
    @Test
    void eachAdminAttendanceChangeMapsToItsCustomerCode() {
        for (String result : List.of("ATTENDED", "ATTENDED_INTERRUPTED", "ATTENDANCE_UNCONFIRMED")) {
            assertThat(plan(IntegrationEvents.ATTENDANCE_CORRECTED,
                    Map.of("correction", "NO_SHOW_REVERSED", "attendanceResult", result)))
                    .isEqualTo(new Plan(List.of(new Send(Recipient.CUSTOMER, "NO_SHOW_REVERSED")), Optional.empty()));
        }
        assertThat(plan(IntegrationEvents.ATTENDANCE_CORRECTED,
                Map.of("correction", "ATTENDANCE_CORRECTED", "attendanceResult", "ABSENT_NO_SHOW")))
                .isEqualTo(new Plan(List.of(new Send(Recipient.CUSTOMER, "ATTENDANCE_CORRECTED")), Optional.empty()));
        assertThatThrownBy(() -> plan(IntegrationEvents.ATTENDANCE_CORRECTED, Map.of("correction", "UNDO")))
                .isInstanceOf(PermanentDeliveryFailure.class);
        assertThatThrownBy(() -> plan(IntegrationEvents.ATTENDANCE_CORRECTED, Map.of()))
                .isInstanceOf(PermanentDeliveryFailure.class);
    }

    /**
     * F1 / PCR-008: a conflicting Accept is the synchronous 409 only, so no rule ever sends
     * LATE_CONFIRM_SCHEDULE_CONFLICT; its catalogue row (V1) stays, unused.
     */
    @Test
    void noRuleSendsTheScheduleConflictCode() {
        assertThat(allSends()).noneMatch(send -> send.code().equals("LATE_CONFIRM_SCHEDULE_CONFLICT"));
        assertThat(catalogue()).contains("LATE_CONFIRM_SCHEDULE_CONFLICT");
    }

    /**
     * The customer's push body is the customer app's in-app text for the same code (templates_en.properties header),
     * read from {@code apps/customer/src/i18n/en.ts}.
     */
    @Test
    void theLateConfirmHoursChangeAndAttendanceCustomerPushBodiesAreTheAppsInAppText() throws IOException {
        String app = Files.readString(RepoFiles.get("apps/customer/src/i18n/en.ts"));
        Properties english = new NotificationTemplates().all().get(Language.EN);
        for (String code : List.of("LATE_CONFIRMATION_RECEIVED", "LATE_CONFIRMATION_EXPIRING",
                "CUSTOMER_CONFIRMATION_EXPIRED", "VENUE_OPENING_HOURS_CHANGED", "CHECK_IN_RECORDED",
                "NO_SHOW_RECORDED", "ATTENDANCE_UNCONFIRMED_COMPLETION", "NO_SHOW_REVERSED", "ATTENDANCE_CORRECTED",
                "BOOKING_CANCELLED_BAN", "TEMPORARY_BAN_ACTIVATED", "BAN_EXPIRED")) {
            String body = english.getProperty(code + ".push.body");
            assertThat(app).as(code).contains(code + ": \"" + body + "\"");
        }
    }

    /** A Manual Booking has no customer (E7-48); BookingStarted sends nothing (PO decision 13 Oct 2026). */
    @Test
    void manualBookingsAndTheStartSendNothing() {
        assertThat(plan(IntegrationEvents.BOOKING_CONFIRMED, Map.of("source", "MANUAL")).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_STARTED, Map.of("source", "MANUAL")).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_STARTED, Map.of()).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_CANCELLED,
                Map.of("terminalReason", "VENUE_CANCELLED_MANUAL_BOOKING", "source", "MANUAL")).isEmpty()).isTrue();
        assertThat(plan(IntegrationEvents.BOOKING_CANCELLED,
                Map.of("terminalReason", "VENUE_OPENING_HOURS_CHANGED", "source", "MANUAL")).isEmpty()).isTrue();
    }

    /**
     * E7-99 (PO decisions 24 Dec 2026): an Online Booking a Platform Admin ended tells its customer twice (In-App + Push,
     * and In-App + Email) and its venue; a Manual Booking tells nobody.
     */
    @Test
    void anAdminEndingABookingTellsTheCustomerAndTheVenueOfAnOnlineOne() {
        for (String reason : List.of("ADMIN_CANCELLED", "ADMIN_CORRECTION")) {
            assertThat(plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", reason)).sends()).as(reason).containsExactly(
                    new Send(Recipient.CUSTOMER, "BOOKING_CANCELLED"),
                    new Send(Recipient.CUSTOMER, "ADMIN_BOOKING_CHANGE"),
                    new Send(Recipient.VENUE, "VENUE_BOOKING_AUTO_CANCELLED"));
            assertThat(plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", reason, "source", "MANUAL")).isEmpty()).as(reason).isTrue();
        }
    }

    /** E7-99: a session ended early did not complete, whatever its result; its BookingCancelled tells the customer. */
    @Test
    void anInterruptedSessionsAttendanceSendsNothing() {
        for (String result : List.of("ATTENDED_INTERRUPTED", "ATTENDANCE_UNCONFIRMED", "NOT_APPLICABLE")) {
            assertThat(plan(IntegrationEvents.ATTENDANCE_RESOLVED, Map.of("attendanceResult", result,
                    IntegrationEvents.INTERRUPTED, true)).isEmpty()).as(result).isTrue();
        }
    }

    /** Every reason BookingCancelled carries is wired since E7-99; an unknown one is refused, never dropped. */
    @Test
    void aMalformedReasonIsAProducerDefect() {
        assertThatThrownBy(() -> plan(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "NOPE")))
                .isInstanceOf(PermanentDeliveryFailure.class);
        assertThatThrownBy(() -> plan(IntegrationEvents.BOOKING_REJECTED, Map.of("terminalReason", "CUSTOMER_CANCELLED")))
                .isInstanceOf(PermanentDeliveryFailure.class);
    }

    // ------------------------------------------------------------------------------- copy rules, arch 08 section 4.5

    /** FR-NTF-04: every code is a BOOKING code for its recipient, so the database requires the Booking ID. */
    @Test
    void everyCodeIsABookingCodeTheRecipientMayReceive() {
        Map<String, String> reference = new HashMap<>();
        Map<String, Set<String>> recipients = new HashMap<>();
        JdbcClient.create(appDataSource).sql("SELECT code, reference_type, recipient_types FROM notification.notification_catalogue")
                .query(rs -> {
                    reference.put(rs.getString("code"), rs.getString("reference_type"));
                    recipients.put(rs.getString("code"), Set.of((String[]) rs.getArray("recipient_types").getArray()));
                });

        for (Send send : allSends()) {
            assertThat(reference.get(send.code())).as(send.code()).isEqualTo("BOOKING");
            assertThat(recipients.get(send.code())).as(send.code()).contains(send.recipient().name());
        }
    }

    /** FR-NTF-07: only BookingCancelled - whose producer wrote CANCELLED - may say "cancelled". */
    @Test
    void aCodeSayingCancelledComesOnlyFromBookingCancelled() {
        for (String type : BookingNotificationRules.eventTypes()) {
            if (type.equals(IntegrationEvents.BOOKING_CANCELLED)) {
                continue;
            }
            for (Map<String, Object> payload : payloadsOf(type)) {
                assertThat(plan(type, payload).sends()).as(type).noneMatch(send -> send.code().contains("CANCELLED"));
            }
        }
    }

    /**
     * E7-118 (FR-BOK-23): T6's two reasons of its own tell the customer once and the venue nothing - ordinary
     * non-response the generic BOOKING_AUTO_CANCELLED (PO decision D2), an account disable its own code, never the
     * non-response one (FR-NTF-06); its three operational reasons keep their entries.
     */
    @Test
    void theExpiredRequestResolutionReasonsTellOnlyTheCustomerAndKeepAccountDisableApart() {
        assertThat(codes(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "VENUE_DID_NOT_RESPOND_IN_TIME")))
                .containsExactly("CUSTOMER BOOKING_AUTO_CANCELLED");
        assertThat(codes(IntegrationEvents.BOOKING_CANCELLED, Map.of("terminalReason", "VENUE_ACCOUNT_DISABLED")))
                .containsExactly("CUSTOMER BOOKING_CANCELLED_VENUE_ACCOUNT_DISABLED");
    }

    /** FR-NTF-06: ordinary expiry, platform account disable and an operational cause are three distinct codes. */
    @Test
    void ordinaryExpiryHasItsOwnCodeApartFromAccountDisableAndOperationalCauses() {
        List<String> expiry = codes(IntegrationEvents.VENUE_RESPONSE_EXPIRED, Map.of());
        List<String> operational = codes(IntegrationEvents.BOOKING_CANCELLED,
                Map.of("terminalReason", "VENUE_EMERGENCY_CLOSURE"));

        assertThat(expiry).containsExactly("CUSTOMER VENUE_RESPONSE_EXPIRED").doesNotContainAnyElementsOf(operational);
        assertThat(expiry).doesNotContain("CUSTOMER BOOKING_CANCELLED_VENUE_ACCOUNT_DISABLED");
        assertThat(catalogue()).contains("VENUE_RESPONSE_EXPIRED", "BOOKING_CANCELLED_VENUE_ACCOUNT_DISABLED",
                "BOOKING_AUTO_CANCELLED");
    }

    /** FR-NTF-05: attendance-unconfirmed completion is its own code, not a parameter of a generic one (E7-61 emits it). */
    @Test
    void attendanceUnconfirmedCompletionIsADistinctCode() {
        assertThat(catalogue()).contains("ATTENDANCE_UNCONFIRMED_COMPLETION");
    }

    /** FR-NTF-08: a re-enabled venue account notifies no customer. */
    @Test
    void aReEnabledVenueAccountHasNoNotificationRule() {
        assertThat(BookingNotificationRules.eventTypes()).doesNotContain("VenueAccountEnabled");
    }

    /** Carry-forwards from E7-43 and E7-44: English push copy for every code, Arabic too for a venue code. */
    @Test
    void everyCodeHasItsPushCopy() {
        Map<Language, Properties> copy = new NotificationTemplates().all();
        List<Send> sends = new ArrayList<>(allSends());
        sends.removeIf(send -> send.code().equals("ADMIN_BOOKING_CHANGE"));     // In-App + Email, no Push (§52.3)
        assertThat(copy.get(Language.EN).getProperty("ADMIN_BOOKING_CHANGE.email.subject")).isNotBlank();
        assertThat(copy.get(Language.EN).getProperty("ADMIN_BOOKING_CHANGE.email.body")).isNotBlank();
        sends.add(VenuePendingRequestExpiringHandler.SEND);
        sends.add(BookingStartsSoonHandler.SEND);
        for (Send send : sends) {
            List<Language> languages = send.recipient() == Recipient.VENUE ? List.of(Language.EN, Language.AR)
                    : List.of(Language.EN);
            for (Language language : languages) {
                for (String part : List.of("title", "body")) {
                    assertThat(copy.get(language).getProperty(send.code() + ".push." + part))
                            .as(language + " " + send.code() + ".push." + part).isNotBlank();
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Every send of every rule over the payloads that matter to it. */
    private static List<Send> allSends() {
        return BookingNotificationRules.eventTypes().stream()
                .flatMap(type -> payloadsOf(type).stream().flatMap(payload -> plan(type, payload).sends().stream()))
                .distinct().toList();
    }

    private static List<Map<String, Object>> payloadsOf(String type) {
        if (type.equals(IntegrationEvents.BOOKING_CANCELLED)) {
            // E7-80: every reason without a cause, and with each cause (Q2)
            return BookingNotificationRules.CANCELLED.keySet().stream()
                    .flatMap(reason -> Stream.concat(Stream.of(Map.<String, Object>of("terminalReason", reason.name())),
                            CAUSES.stream().map(cause -> Map.<String, Object>of("terminalReason", reason.name(),
                                    IntegrationEvents.CANCEL_CAUSE, cause))))
                    .toList();
        }
        if (type.equals(IntegrationEvents.BOOKING_REJECTED)) {
            return Stream.of(BookingTerminalReason.VENUE_REJECTED, BookingTerminalReason.REJECTED_AFTER_EXPIRY)
                    .map(reason -> Map.<String, Object>of("terminalReason", reason.name())).toList();
        }
        if (type.equals(IntegrationEvents.ATTENDANCE_RESOLVED)) {
            return List.of(Map.of("attendanceResult", "ATTENDED"), Map.of("attendanceResult", "ATTENDANCE_UNCONFIRMED"),
                    Map.of("attendanceResult", "NOT_APPLICABLE", "source", "MANUAL"));
        }
        if (type.equals(IntegrationEvents.ATTENDANCE_CORRECTED)) {
            return List.of(Map.of("correction", "NO_SHOW_REVERSED"), Map.of("correction", "ATTENDANCE_CORRECTED"));
        }
        if (type.equals(IntegrationEvents.TIMER_PAUSED) || type.equals(IntegrationEvents.TIMER_RESUMED)) {
            return List.of(Map.of("pauseKind", "LATE_CONFIRM"), Map.of("pauseKind", "VENUE_RESPONSE"));
        }
        return List.of(Map.of(), Map.of("source", "MANUAL"));
    }

    private Set<String> catalogue() {
        return Set.copyOf(JdbcClient.create(appDataSource).sql("SELECT code FROM notification.notification_catalogue")
                .query(String.class).list());
    }

    private static List<String> codes(String type, Map<String, Object> payload) {
        return plan(type, payload).sends().stream().map(send -> send.recipient() + " " + send.code()).toList();
    }

    private static Plan plan(String type, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bookingId", UUID.randomUUID().toString());
        payload.put("customerId", UUID.randomUUID().toString());
        payload.put("venueId", UUID.randomUUID().toString());
        payload.putAll(extra);
        return BookingNotificationRules.planFor(new OutboxEvent(1, type, "BOOKING", UUID.randomUUID(),
                JSON.valueToTree(payload), UUID.randomUUID(), Instant.EPOCH, 0));
    }
}
