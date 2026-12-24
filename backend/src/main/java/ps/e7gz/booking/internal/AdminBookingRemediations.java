package ps.e7gz.booking.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminAlerts;
import ps.e7gz.admin.api.NewAdminAlert;
import ps.e7gz.audit.api.AuditActor;
import ps.e7gz.audit.api.AuditRecord;
import ps.e7gz.audit.api.AuditWriter;
import ps.e7gz.booking.api.AttendanceBookings;
import ps.e7gz.booking.api.InterruptionAttendance;
import ps.e7gz.booking.api.LateConfirmClosures;
import ps.e7gz.booking.internal.VenueAnswerStore.Facts;
import ps.e7gz.common.codes.ActorType;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.codes.BookingSource;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.inventory.ledger.api.ActiveReservation;
import ps.e7gz.inventory.ledger.api.ReservationLedger;
import ps.e7gz.inventory.ledger.api.ReservationOwner;
import ps.e7gz.loyalty.api.BookingFeeRefunds;
import ps.e7gz.loyalty.api.BookingRewards;
import ps.e7gz.messaging.api.IdempotentRequest;
import ps.e7gz.messaging.api.IdempotentResult;
import ps.e7gz.messaging.api.Idempotency;
import ps.e7gz.messaging.api.Outbox;
import ps.e7gz.messaging.api.StoredResponse;
import ps.e7gz.operations.api.ResponseTimerPauses;
import ps.e7gz.scheduling.api.ScheduledJobs;

/**
 * The Platform Admin ends a booking that is not terminal yet (FRS sections 2.1, 2.6 and 2.10, Product v5.0 section 54.4;
 * E7-99). The action decides the reason, never the Admin (PO decision 2 Dec 2026, E7-98):
 * <ul>
 *   <li>{@link Action#CANCEL}: PENDING, VENUE_RESPONSE_EXPIRED, AWAITING_CUSTOMER_CONFIRMATION or CONFIRMED -> CANCELLED /
 *       ADMIN_CANCELLED;</li>
 *   <li>{@link Action#TERMINATE_ACTIVE}: ACTIVE -> CANCELLED / ADMIN_CANCELLED;</li>
 *   <li>{@link Action#CORRECT}: any of the five -> CANCELLED / ADMIN_CORRECTION.</li>
 * </ul>
 * Any other status, and an ACTIVE booking whose {@code endAt} has passed (its completion, T5, is only late: there is no
 * session left to end), is ADMIN_ACTION_NOT_ALLOWED. A CONFIRMED booking is cancelled even after its {@code startAt}
 * while its start (T4) has not run, as for the venue (PO decision 6 Oct 2026).
 *
 * <p>One command at one instant, under the booking's Customer, Venue and Resource locks with the Admin bound
 * ({@link CommandScope#adminCascade}): what the booking's state holds is closed as every other cancellation closes it -
 * an emergency-paused response timer, the Late Confirmation with its hold, the reservation, the jobs -, then the ADMIN
 * history row and the audit row with the mandatory reason (FR-AUD-06). An ACTIVE booking's attendance is resolved from
 * its evidence as for any interruption (FR-ATT-10, {@link InterruptionAttendance}).
 *
 * <p>An Online Booking's fee decision rests on an explicit, audited service-loss assessment, which the database requires
 * for both reasons (FR-PTS-15): confirmed for a cancellation or termination - the customer is not at fault, FULL -, and
 * the Admin's own {@code serviceFailure} for a correction (FRS section 2.6). A Manual Booking has no fee and no customer.
 * The customer and the venue are told from {@code BookingCancelled} (PO decisions 24 Dec 2026).
 */
@Component
public class AdminBookingRemediations {

    private static final Logger log = LoggerFactory.getLogger(AdminBookingRemediations.class);

    public enum Action {
        CANCEL(BookingTerminalReason.ADMIN_CANCELLED, BookingAuditAction.ADMIN_CANCELLED_BOOKING),
        TERMINATE_ACTIVE(BookingTerminalReason.ADMIN_CANCELLED, BookingAuditAction.ADMIN_TERMINATED_ACTIVE_BOOKING),
        CORRECT(BookingTerminalReason.ADMIN_CORRECTION, BookingAuditAction.ADMIN_CORRECTED_BOOKING);

        private final BookingTerminalReason reason;
        private final BookingAuditAction audit;

        Action(BookingTerminalReason reason, BookingAuditAction audit) {
            this.reason = reason;
            this.audit = audit;
        }

        boolean allows(BookingStatus status) {
            return switch (status) {
                case PENDING, VENUE_RESPONSE_EXPIRED, AWAITING_CUSTOMER_CONFIRMATION, CONFIRMED ->
                        this != TERMINATE_ACTIVE;
                case ACTIVE -> this != CANCEL;
                default -> false;
            };
        }
    }

    private final CommandRunner runner;
    private final Idempotency idempotency;
    private final AdminBookings bookings;
    private final VenueAnswerStore store;
    private final ReservationLedger ledger;
    private final LateConfirmClosures closures;
    private final ResponseTimerPauses pauses;
    private final ExpiredRequestResolutions expired;
    private final InterruptionAttendance interruptions;
    private final BookingFeeRefunds refunds;
    private final BookingRewards rewards;
    private final ScheduledJobs jobs;
    private final Outbox outbox;
    private final AuditWriter audit;
    private final AdminAlerts alerts;

    AdminBookingRemediations(CommandRunner runner, Idempotency idempotency, AdminBookings bookings,
                             VenueAnswerStore store, ReservationLedger ledger, LateConfirmClosures closures,
                             ResponseTimerPauses pauses, ExpiredRequestResolutions expired,
                             InterruptionAttendance interruptions, BookingFeeRefunds refunds, BookingRewards rewards,
                             ScheduledJobs jobs, Outbox outbox, AuditWriter audit, AdminAlerts alerts) {
        this.runner = runner;
        this.idempotency = idempotency;
        this.bookings = bookings;
        this.store = store;
        this.ledger = ledger;
        this.closures = closures;
        this.pauses = pauses;
        this.expired = expired;
        this.interruptions = interruptions;
        this.refunds = refunds;
        this.rewards = rewards;
        this.jobs = jobs;
        this.outbox = outbox;
        this.audit = audit;
        this.alerts = alerts;
    }

    /**
     * Ends the booking once per Idempotency-Key (ADR-015) and answers it as it is then, history included.
     *
     * @param serviceFailure whether the Booking Fee is refunded; always true for a cancellation or termination
     */
    public <R> IdempotentResult<R> end(UUID adminId, UUID bookingId, Action action, String reason,
                                       boolean serviceFailure, IdempotentRequest key, StoredResponse<R> response,
                                       Function<AdminBookings.Detail, R> view) {
        Objects.requireNonNull(view, "view");
        Command<AdminBookings.Detail> remediation = remediation(adminId, bookingId, action, reason, serviceFailure);
        return runner.run(idempotency.wrap(Objects.requireNonNull(key, "key"), response,
                new Body<>(remediation.scope(), context -> view.apply(remediation.execute(context)))));
    }

    /** The same command without an Idempotency-Key record: package-private, for this package's tests. */
    AdminBookings.Detail end(UUID adminId, UUID bookingId, Action action, String reason, boolean serviceFailure) {
        return runner.run(remediation(adminId, bookingId, action, reason, serviceFailure));
    }

    private Command<AdminBookings.Detail> remediation(UUID adminId, UUID bookingId, Action action, String reason,
                                    boolean serviceFailure) {
        Objects.requireNonNull(adminId, "adminId");
        Objects.requireNonNull(action, "action");
        if (reason == null || reason.isBlank()) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "reason");
        }
        if (action != Action.CORRECT && !serviceFailure) {
            throw new IllegalArgumentException(action + " is always a full refund (FRS section 2.6)");
        }
        FindBooking.Keys keys = runner.run(new FindBooking(store, bookingId))
                .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND));
        CommandScope scope = CommandScope.adminCascade(adminId, CorrelationId.require(), keys.scope().lockSet());
        return new Body<>(scope, context -> end(context, adminId, bookingId, action, reason.strip(),
                serviceFailure));
    }

    private AdminBookings.Detail end(CommandContext context, UUID adminId, UUID bookingId, Action action,
                                     String reason, boolean serviceFailure) {
        Instant now = context.commandNow();
        Facts booking = store.facts(context, bookingId)
                .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND));
        BookingStatus from = booking.status();
        if (!action.allows(from) || (from == BookingStatus.ACTIVE && !booking.endAt().isAfter(now))) {
            throw new ApiException(ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
        }
        boolean online = booking.source() == BookingSource.ONLINE;

        ActiveReservation reservation = holdsReservation(from) ? ownReservation(context, booking) : null;
        if (from == BookingStatus.AWAITING_CUSTOMER_CONFIRMATION) {
            closures.closeForCancellation(context, bookingId, action.reason, now);          // releases its hold
        }
        if (from == BookingStatus.PENDING && booking.responsePaused()) {
            Duration accumulated = store.endResponsePause(context, bookingId, now)          // FR-OPS-37
                    .orElseThrow(() -> integrityFailure(bookingId, "the paused response timer did not end"));
            pauses.closeOpen(context, bookingId, now, accumulated);
        }
        if (!store.terminate(context, bookingId, from, BookingStatus.CANCELLED, action.reason, now, null)) {
            throw integrityFailure(bookingId, "the booking left " + from + " under the command's locks");
        }
        if (reservation != null && !ledger.release(context, reservation.id(), now, action.reason.name())) {
            throw integrityFailure(bookingId, "the booking's reservation was not released");
        }
        UUID history = store.insertTransition(context, bookingId, now, from, BookingStatus.CANCELLED, action.reason,
                ActorType.ADMIN, adminId, CorrelationId.require());
        withdrawJobs(context, bookingId, from);
        AttendanceResult attendance = from != BookingStatus.ACTIVE ? null
                : interruptions.resolveInterrupted(context, new AttendanceBookings.Booking(bookingId,
                        booking.venueId(), booking.resourceId(), booking.customerId(), booking.source(),
                        BookingStatus.CANCELLED, booking.startAt(), booking.endAt()));
        AuditRecord.Builder record = AuditRecord.builder(action.audit, AuditActor.admin(adminId), bookingId,
                        CorrelationId.require())
                .reason(reason)
                .stateChange(from.name(), BookingStatus.CANCELLED.name())
                .contextVenue(booking.venueId());
        if (action == Action.CORRECT) {
            record.payload(Map.of(BookingAuditAction.SERVICE_FAILURE, serviceFailure));
        }
        audit.write(context, record.build());
        if (online) {
            refunds.recordAdminDecision(context, adminId, booking.customerId(), bookingId, history, serviceFailure,
                    reason);
            if (attendance == AttendanceResult.ATTENDED_INTERRUPTED) {
                rewards.reconcileCorrection(context, adminId, booking.customerId(), bookingId);     // zero points
            }
        }
        outbox.publish(context, online ? BookingEvents.cancelled(booking, action.reason)
                : BookingEvents.manualCancelled(booking, action.reason));
        return bookings.detail(context, bookingId);
    }

    /** AWAITING holds a Late Confirmation Hold instead, and an expired request holds nothing. */
    private static boolean holdsReservation(BookingStatus status) {
        return status == BookingStatus.PENDING || status == BookingStatus.CONFIRMED || status == BookingStatus.ACTIVE;
    }

    /** A job a worker already holds is left to it: its fire re-reads the booking and supersedes itself. */
    private void withdrawJobs(CommandContext context, UUID bookingId, BookingStatus from) {
        switch (from) {
            case PENDING -> jobs.supersede(context, VenueAnswers.venueResponseExpiryKey(bookingId));
            case VENUE_RESPONSE_EXPIRED -> expired.withdraw(context, bookingId);
            case CONFIRMED, ACTIVE -> {
                jobs.supersede(context, ManualBookingCommand.bookingStartKey(bookingId));
                jobs.supersede(context, ManualBookingCommand.bookingCompleteKey(bookingId));
            }
            default -> {
                // AWAITING: its timers went with the Late Confirmation's closure
            }
        }
    }

    /** The booking's own active BOOKING reservation over exactly its Resource and interval (D11, E7-47). */
    private ActiveReservation ownReservation(CommandContext context, Facts booking) {
        ActiveReservation reservation = ledger.activeOf(context, ReservationOwner.booking(booking.bookingId()))
                .orElseThrow(() -> integrityFailure(booking.bookingId(),
                        booking.status() + " booking holds no active reservation"));
        if (!reservation.resourceId().equals(booking.resourceId())
                || !reservation.plannedStart().equals(booking.startAt())
                || !reservation.plannedEnd().equals(booking.endAt())) {
            throw integrityFailure(booking.bookingId(),
                    "the reservation does not match the booking's Resource and interval");
        }
        return reservation;
    }

    /** A data defect, never a refusal: 500, rolled back, with its SEV_1 alert (E7-56). */
    private IllegalStateException integrityFailure(UUID bookingId, String detail) {
        log.error("Booking integrity failure: {} (bookingId={}, correlationId={})", detail, bookingId,
                CorrelationId.current().map(UUID::toString).orElse("none"));
        CorrelationId.current().ifPresent(correlation -> alerts.raiseAfterRollback(
                NewAdminAlert.bookingIntegrityFailure(bookingId, detail, correlation)));
        return new IllegalStateException("Booking " + bookingId + " integrity failure: " + detail);
    }

    /** Category B: the management of an existing commitment (FRS section 2.3). */
    private record Body<R>(CommandScope scope, Function<CommandContext, R> body) implements Command<R> {

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.B_EXISTING_COMMITMENT_OPERATIONAL;
        }

        @Override
        public R execute(CommandContext context) {
            return body.apply(context);
        }
    }
}
