package ps.e7gz.booking.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ps.e7gz.booking.api.LateConfirmClosures;
import ps.e7gz.booking.internal.VenueAnswerStore.Facts;
import ps.e7gz.common.codes.ActorType;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.identity.api.AccountDeletionBookings;
import ps.e7gz.inventory.ledger.api.ActiveReservation;
import ps.e7gz.inventory.ledger.api.ReservationLedger;
import ps.e7gz.inventory.ledger.api.ReservationOwner;
import ps.e7gz.loyalty.api.BookingFeeRefunds;
import ps.e7gz.messaging.api.Outbox;
import ps.e7gz.operations.api.ResponseTimerPauses;
import ps.e7gz.scheduling.api.ScheduledJobs;

/**
 * The Booking side of an account deletion (O19; PCR-016; E7-127), Identity's {@link AccountDeletionBookings}: each open
 * Online Booking of the deleted Customer ends CANCELLED / {@code ACCOUNT_DELETED} at the command instant, in the
 * anonymising command - the steps of the Ban cascade ({@link BanCascadeCancellation}) with a SYSTEM actor, and:
 * <ul>
 *   <li>the bookings are chosen here, under the locks {@code begin_command} took on every booking of the User, so one
 *       that was accepted or created while the deletion waited is among them ({@link #OPEN});</li>
 *   <li>VENUE_RESPONSE_EXPIRED is one of them, which a Ban leaves alone (FR-TRS-20): no reservation to release - the
 *       expiry released it, and one still active is an integrity defect, as at T6 - and its T6 is withdrawn. No Late
 *       Confirm can follow;</li>
 *   <li>the Booking Fee decision of each booking is NOT_APPLICABLE and zero ({@code booking.expected_fee_treatment}):
 *       the one the database requires of every terminal Online Booking ({@code loyalty.assert_booking}), and no Points
 *       or Wallet row;</li>
 *   <li>{@code BookingCancelled} tells the venue alone (E7-55's consumer, PCR-016 item 4).</li>
 * </ul>
 * A booking that does not hold what its state says is a data defect: {@link IllegalStateException}, and the whole
 * deletion rolls back.
 */
@Component
class AccountDeletionCancellation implements AccountDeletionBookings {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionCancellation.class);
    static final BookingTerminalReason REASON = BookingTerminalReason.ACCOUNT_DELETED;

    /**
     * PCR-016 item 1. CONFIRMED only before its start: one whose start has passed while T4 is late counts as started
     * and continues (PO decision 19 Oct 2026, as for a Ban). The other three are open whatever their times say.
     */
    static final String OPEN = """
            SELECT b.id
              FROM booking.booking b
             WHERE b.customer_id = :customerId AND b.source = 'ONLINE'
               AND (b.status IN ('PENDING','VENUE_RESPONSE_EXPIRED','AWAITING_CUSTOMER_CONFIRMATION')
                    OR (b.status = 'CONFIRMED' AND b.start_at > :now))
             ORDER BY b.id
            """;

    private final VenueAnswerStore store;
    private final ReservationLedger ledger;
    private final BookingFeeRefunds refunds;
    private final ScheduledJobs jobs;
    private final Outbox outbox;
    private final ResponseTimerPauses pauses;
    private final LateConfirmClosures closures;
    private final ExpiredRequestResolutions expiredRequests;

    AccountDeletionCancellation(VenueAnswerStore store, ReservationLedger ledger, BookingFeeRefunds refunds,
                                ScheduledJobs jobs, Outbox outbox, ResponseTimerPauses pauses,
                                LateConfirmClosures closures, ExpiredRequestResolutions expiredRequests) {
        this.store = store;
        this.ledger = ledger;
        this.refunds = refunds;
        this.jobs = jobs;
        this.outbox = outbox;
        this.pauses = pauses;
        this.closures = closures;
        this.expiredRequests = expiredRequests;
    }

    @Override
    public void accountDeleted(CommandContext command, UUID userId) {
        Objects.requireNonNull(userId, "userId");
        Instant at = command.commandNow();
        List<UUID> open = command.jdbc().sql(OPEN)
                .param("customerId", userId)
                .param("now", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .query(UUID.class).list();
        List<BookingFeeRefunds.Decision> decisions = new ArrayList<>();
        for (UUID bookingId : open) {
            decisions.add(cancel(command, store.facts(command, bookingId).orElseThrow(), at));
        }
        refunds.recordDecisions(command, decisions);
    }

    private BookingFeeRefunds.Decision cancel(CommandContext command, Facts booking, Instant at) {
        UUID bookingId = booking.bookingId();
        BookingStatus from = booking.status();
        if (from == BookingStatus.AWAITING_CUSTOMER_CONFIRMATION) {
            closures.closeForCancellation(command, bookingId, REASON, at);              // releases its hold, too
        }
        Optional<ActiveReservation> room = ledger.activeOf(command, ReservationOwner.booking(bookingId));
        boolean holdsRoom = from == BookingStatus.PENDING || from == BookingStatus.CONFIRMED;
        if (room.isPresent() != holdsRoom) {
            throw integrityFailure(bookingId, from + (holdsRoom ? " booking holds no active reservation"
                    : " booking still holds a reservation"));
        }
        if (from == BookingStatus.PENDING && booking.responsePaused()) {
            Duration accumulated = store.endResponsePause(command, bookingId, at)
                    .orElseThrow(() -> integrityFailure(bookingId, "the paused response timer did not end"));
            pauses.closeOpen(command, bookingId, at, accumulated);
        }
        if (!store.terminate(command, bookingId, from, BookingStatus.CANCELLED, REASON, at, null)) {
            throw integrityFailure(bookingId, "the booking left " + from + " under the command's locks");
        }
        room.ifPresent(reservation -> ledger.release(command, reservation.id(), at, REASON.name()));
        UUID history = store.insertTransition(command, bookingId, at, from, BookingStatus.CANCELLED, REASON,
                ActorType.SYSTEM, null, CorrelationId.require());
        switch (from) {
            case PENDING -> jobs.supersede(command, VenueAnswers.venueResponseExpiryKey(bookingId));            // T1
            case VENUE_RESPONSE_EXPIRED -> expiredRequests.withdraw(command, bookingId);                        // T6
            case CONFIRMED -> jobs.supersede(command, ManualBookingCommand.bookingStartKey(bookingId));         // T4
            default -> { }                                              // AWAITING: T2 and T3 went with the closure
        }
        outbox.publish(command, BookingEvents.cancelled(booking, REASON));
        return new BookingFeeRefunds.Decision(booking.customerId(), bookingId, history);
    }

    private static IllegalStateException integrityFailure(UUID bookingId, String detail) {
        log.error("Booking integrity failure: {} (bookingId={}, correlationId={})", detail, bookingId,
                CorrelationId.current().map(UUID::toString).orElse("none"));
        return new IllegalStateException("Booking " + bookingId + " integrity failure in the account deletion: "
                + detail);
    }
}
