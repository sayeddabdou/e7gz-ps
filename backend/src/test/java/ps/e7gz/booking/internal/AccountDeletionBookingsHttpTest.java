package ps.e7gz.booking.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.booking.internal.LateConfirmDb.attempt;
import static ps.e7gz.booking.internal.LateConfirmDb.reservations;
import static ps.e7gz.booking.internal.VenueAnswerDb.OWNER;
import static ps.e7gz.booking.internal.VenueAnswerDb.booking;
import static ps.e7gz.booking.internal.VenueAnswerDb.events;
import static ps.e7gz.booking.internal.VenueAnswerDb.history;
import static ps.e7gz.booking.internal.VenueAnswerDb.job;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import ps.e7gz.attendance.internal.AttendanceFlows;
import ps.e7gz.booking.internal.BookingFlows.Booking;
import ps.e7gz.booking.internal.LateConfirmDb.Reservation;
import ps.e7gz.booking.internal.VenueAnswerDb.BookingRow;
import ps.e7gz.booking.internal.VenueAnswerDb.HistoryRow;
import ps.e7gz.booking.internal.VenueAnswerDb.JobRow;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.identity.api.AccountDeletionBookings;
import ps.e7gz.inventory.ledger.api.ReservationLedger;
import ps.e7gz.loyalty.api.BookingFeePayments;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.Outbox;
import ps.e7gz.notification.internal.NotificationFlows;
import ps.e7gz.scheduling.api.ScheduledJobs;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.boundary.TestCommands;
import ps.e7gz.support.fixtures.Fixtures;
import ps.e7gz.tournament.internal.TournamentFlows;
import ps.e7gz.venue.api.VenueContacts;

/**
 * E7-127 (PCR-016): the Platform Admin's anonymisation cancels the Customer's open Online Bookings in its own command.
 * Real bookings, made and moved by their own commands ({@link BookingFlows}), and the real admin route against the real
 * database, whose guards accept every commit. The database's own transition matrix is
 * {@code ManualActiveCancelProvenanceTest}'s; the fee decision under a non-zero fee is
 * {@link BookingFeeNonZeroIntegrationTest}'s.
 */
@AutoConfigureMockMvc
class AccountDeletionBookingsHttpTest extends IntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens tokens;

    @Autowired
    ApplicationContext context;

    @Autowired
    CommandRunner runner;

    @Autowired
    VenueAnswers answers;

    BookingFlows flows;
    NotificationFlows notifications;
    CorrelationId.Scope correlation;
    UUID admin;

    @BeforeEach
    void setUp() {
        correlation = CorrelationId.open(CorrelationId.generate());
        flows = BookingFlows.of(context);
        notifications = NotificationFlows.of(context);
        admin = Fixtures.anAdmin().create().id();
    }

    @AfterEach
    void tearDown() {
        correlation.close();
    }

    // --------------------------------------------------------------------------------------- the four open states

    /**
     * PCR-016 item 1: one customer with a booking in each open state. All four end CANCELLED / ACCOUNT_DELETED at the
     * anonymisation's own instant, by the system; the room, the Late Confirm hold and the commitments are released, and
     * no job of theirs is left to fire.
     */
    @Test
    void everyOpenBookingIsCancelledInTheAnonymisationItself() throws Exception {
        OpenBookings open = openBookings();
        List<Reservation> releasedByTheExpiry = reservations(open.expired().bookingId());

        anonymise(open.customerId()).andExpect(status().isOk());

        assertCancelledByTheDeletion(open.pending(), "PENDING");
        assertCancelledByTheDeletion(open.expired(), "VENUE_RESPONSE_EXPIRED");
        assertCancelledByTheDeletion(open.awaiting(), "AWAITING_CUSTOMER_CONFIRMATION");
        assertCancelledByTheDeletion(open.confirmed(), "CONFIRMED");

        Instant at = anonymisedAt(open.customerId());
        assertThat(reservations(open.pending().bookingId())).singleElement()
                .satisfies(room -> assertReleasedByTheDeletion(room, "BOOKING", at));
        assertThat(reservations(open.confirmed().bookingId())).singleElement()
                .satisfies(room -> assertReleasedByTheDeletion(room, "BOOKING", at));
        assertThat(reservations(open.awaiting().bookingId())).last()
                .satisfies(hold -> assertReleasedByTheDeletion(hold, "LATE_CONFIRM_HOLD", at));
        assertThat(reservations(open.expired().bookingId())).as("nothing was held: the expiry had released it")
                .isEqualTo(releasedByTheExpiry);
        assertThat(attempt(open.awaiting().bookingId())).hasValueSatisfying(late -> {
            assertThat(late.closedAt()).isEqualTo(at);
            assertThat(late.response()).as("the customer never answered").isNull();
        });

        assertThat(jobStatus(BookingFlows.responseExpiryKey(open.pending().bookingId()))).isEqualTo("SUPERSEDED");
        assertThat(jobStatus(BookingFlows.expiredResolutionKey(open.expired().bookingId()))).isEqualTo("SUPERSEDED");
        assertThat(jobStatus(LateConfirmDb.t2(open.awaiting().bookingId()))).isEqualTo("SUPERSEDED");
        assertThat(jobStatus(LateConfirmDb.t3(open.awaiting().bookingId()))).isEqualTo("SUPERSEDED");
        assertThat(jobStatus(BookingFlows.bookingStartKey(open.confirmed().bookingId()))).isEqualTo("SUPERSEDED");
    }

    /** The rooms are really free: the venue sells each of the four intervals again, through its own command. */
    @Test
    void theVenueCanSellTheRoomsAgainAtOnce() throws Exception {
        OpenBookings open = openBookings();

        anonymise(open.customerId()).andExpect(status().isOk());

        for (Booking cancelled : open.all()) {
            UUID sold = flows.manualOnRoomOf(cancelled, cancelled.startAt(), 60);
            assertThat(booking(sold).status()).isEqualTo("CONFIRMED");
        }
    }

    /**
     * PCR-016 item 1: "no Late Confirm can follow", and a request the venue had not answered can no longer be accepted.
     * Both answer that the booking changed meanwhile, and nothing is written.
     */
    @Test
    void theVenueCanNeitherLateConfirmNorAcceptADeletedAccountsRequest() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        Booking pending = customer.nextPending(Duration.ZERO);
        Booking expired = expired(customer, Duration.ofHours(2));
        anonymise(expired.customerId()).andExpect(status().isOk());
        List<HistoryRow> before = history(expired.bookingId());

        mvc.perform(post("/api/v1/venue/bookings/{id}/late-confirm", expired.bookingId())
                        .header("Authorization", "Bearer " + tokens.issue(AuthSubjectType.VENUE,
                                expired.venueAccountId()))
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("BOOKING_STATE_CHANGED"));

        assertThat(attempt(expired.bookingId())).as("no Late Confirm was ever sent").isEmpty();
        assertThat(history(expired.bookingId())).isEqualTo(before);
        assertThat(flows.acceptRefusal(pending)).isEqualTo(ApiErrorCode.BOOKING_STATE_CHANGED);
        assertThat(booking(pending.bookingId()).status()).isEqualTo("CANCELLED");
    }

    // -------------------------------------------------------------------------------------------- what continues

    /** PCR-016 item 2: a running session is not touched; it completes at its end and its attendance resolves as usual. */
    @Test
    void anActiveBookingContinuesAndCompletesNormally() throws Exception {
        Booking active = flows.active(Duration.ofMinutes(5));
        AttendanceFlows.of(context).checkIn(active.venueAccountId(), active.bookingId());
        BookingRow before = booking(active.bookingId());
        List<HistoryRow> historyBefore = history(active.bookingId());
        List<Reservation> roomBefore = reservations(active.bookingId());

        anonymise(active.customerId()).andExpect(status().isOk());

        assertThat(booking(active.bookingId())).isEqualTo(before);
        assertThat(before.status()).isEqualTo("ACTIVE");
        assertThat(history(active.bookingId())).isEqualTo(historyBefore);
        assertThat(reservations(active.bookingId())).isEqualTo(roomBefore);

        Booking ended = flows.pastItsEnd(active, Duration.ofMinutes(1));
        assertThat(flows.fireCompletion(ended)).isTrue();
        assertThat(booking(ended.bookingId()).status()).isEqualTo("COMPLETED");
        assertThat(booking(ended.bookingId()).terminalReason()).isNull();
        assertThat(OWNER.sql("SELECT result FROM attendance.attendance_record WHERE booking_id = :id")
                .param("id", ended.bookingId()).query(String.class).list()).containsExactly("ATTENDED");
    }

    /**
     * PCR-016 item 1 cancels a CONFIRMED booking "before Start" only. One whose start has passed while its start job is
     * late counts as started (PO decision 19 Oct 2026, as for a Ban), so it stays and the late job still starts it.
     */
    @Test
    void aConfirmedBookingWhoseStartHasPassedCountsAsStartedAndContinues() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        Booking started = customer.nextConfirmedWithOverdueStart(Duration.ofMinutes(2));
        Booking future = customer.nextConfirmed(Duration.ofHours(6));
        BookingRow before = booking(started.bookingId());

        anonymise(started.customerId()).andExpect(status().isOk());

        assertThat(booking(started.bookingId())).isEqualTo(before);
        assertCancelledByTheDeletion(future, "CONFIRMED");
        assertThat(flows.fireStart(started)).isTrue();
        assertThat(booking(started.bookingId()).status()).isEqualTo("ACTIVE");
    }

    /** PCR-016 items 2 and 7: finished bookings keep their reason; Manual Bookings and other customers are not touched. */
    @Test
    void finishedManualAndOtherCustomersBookingsAreLeftAlone() throws Exception {
        List<Booking> venue = flows.twoPendingAndAnActiveAtOneVenue(Duration.ofMinutes(5));
        Booking another = venue.get(0);
        Booking ofTheDeleted = venue.get(2);
        BookingFlows.Customer customer = flows.customer();
        Booking cancelledByCustomer = customer.nextPending(Duration.ZERO);
        flows.customerCancels(cancelledByCustomer);
        UUID manual = flows.manualOnRoomOf(cancelledByCustomer, cancelledByCustomer.startAt(), 60);
        BookingRow anotherBefore = booking(another.bookingId());
        BookingRow cancelledBefore = booking(cancelledByCustomer.bookingId());
        BookingRow manualBefore = booking(manual);

        anonymise(ofTheDeleted.customerId()).andExpect(status().isOk());
        anonymise(cancelledByCustomer.customerId()).andExpect(status().isOk());

        assertThat(booking(another.bookingId())).isEqualTo(anotherBefore);
        assertThat(anotherBefore.status()).isEqualTo("PENDING");
        assertThat(booking(cancelledByCustomer.bookingId())).isEqualTo(cancelledBefore);
        assertThat(cancelledBefore.terminalReason()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(booking(manual)).isEqualTo(manualBefore);
        assertThat(manualBefore.status()).isEqualTo("CONFIRMED");
    }

    // ------------------------------------------------------------------------------ a customer who plays as well

    /**
     * One deletion for a customer with a booking in each open state, a place in a Tournament being played and one in a
     * Tournament still filling: the bookings are cancelled and, at the same instant, both places end (FR-TRN-26, which
     * PCR-016 item 7 leaves as it is). The Tournaments go on - status, rooms and the other players as they were.
     */
    @Test
    void openBookingsAndPlacesInLiveTournamentsEndInTheSameDeletion() throws Exception {
        OpenBookings open = openBookings();
        TournamentFlows tournaments = TournamentFlows.of(context);
        UUID playing = tournaments.openTournament();
        tournaments.join(open.customerId(), playing);
        UUID opponent = tournaments.joinNew(playing, 8).getFirst();
        tournaments.start(playing);
        UUID filling = tournaments.openTournament();
        tournaments.join(open.customerId(), filling);
        List<String> before = List.of(tournament(playing), tournament(filling));
        assertThat(before).as("status and rooms held").containsExactly("ACTIVE 2", "WAITING_FOR_PLAYERS 2");

        anonymise(open.customerId()).andExpect(status().isOk());

        assertCancelledByTheDeletion(open.pending(), "PENDING");
        assertCancelledByTheDeletion(open.expired(), "VENUE_RESPONSE_EXPIRED");
        assertCancelledByTheDeletion(open.awaiting(), "AWAITING_CUSTOMER_CONFIRMATION");
        assertCancelledByTheDeletion(open.confirmed(), "CONFIRMED");
        for (UUID tournament : List.of(playing, filling)) {
            assertThat(TournamentFlows.participant(tournament, open.customerId()))
                    .isEqualTo("INELIGIBLE:ACCOUNT_DELETED");
            assertThat(OWNER.sql("SELECT status_changed_at FROM tournament.tournament_participant "
                            + "WHERE tournament_id = :t AND user_id = :u")
                    .param("t", tournament).param("u", open.customerId()).query(OffsetDateTime.class).single()
                    .toInstant()).as("the bookings' own instant").isEqualTo(anonymisedAt(open.customerId()));
        }
        assertThat(List.of(tournament(playing), tournament(filling))).isEqualTo(before);
        assertThat(TournamentFlows.participant(playing, opponent)).isEqualTo("JOINED:");
    }

    // -------------------------------------------------------------------------------- states around a deadline

    /** An emergency had paused both countdowns: the pauses end with the bookings, and no open pause row is left. */
    @Test
    void aPausedRequestAndAPausedLateConfirmAreCancelledAndTheirPausesEnd() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        Booking pending = customer.nextPending(Duration.ZERO);
        Booking awaiting = customer.nextLateConfirmed(Duration.ofHours(2));
        VenueAnswerDb.paused(pending.bookingId());
        LateConfirmDb.lateConfirmPaused(awaiting.bookingId());

        anonymise(pending.customerId()).andExpect(status().isOk());

        assertCancelledByTheDeletion(pending, "PENDING");
        assertCancelledByTheDeletion(awaiting, "AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(VenueAnswerDb.responsePaused(pending.bookingId())).isFalse();
        for (Booking paused : List.of(pending, awaiting)) {
            assertThat(VenueAnswerDb.count("operations.booking_timer_pause_history WHERE booking_id = :id "
                    + "AND pause_ended_at IS NULL", paused.bookingId())).as("open pauses").isZero();
        }
        assertThat(jobStatus(BookingFlows.responseExpiryKey(pending.bookingId()))).isEqualTo("SUPERSEDED");
        assertThat(jobStatus(LateConfirmDb.t2(awaiting.bookingId()))).isEqualTo("SUPERSEDED");
    }

    /** The customer's window has closed but its timeout has not run yet: still open, so still cancelled. */
    @Test
    void aLateConfirmWhoseWindowHasClosedIsCancelledBeforeItsTimeoutRuns() throws Exception {
        Booking awaiting = flows.lateConfirmed();
        flows.lateConfirmDeadlinePassedBeforeT2(awaiting);

        anonymise(awaiting.customerId()).andExpect(status().isOk());

        assertCancelledByTheDeletion(awaiting, "AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(reservations(awaiting.bookingId())).noneMatch(Reservation::active);
    }

    /**
     * A Ban leaves a missed request alone (FR-TRS-20 does not name it), so a banned customer can still hold one at
     * deletion: it is cancelled too. What the Ban had cancelled keeps USER_BANNED (PCR-016 item 2).
     */
    @Test
    void aBannedCustomersMissedRequestIsCancelledAndTheBansCancellationsKeepTheirReason() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        Booking expired = expired(customer, Duration.ofHours(2));
        Booking cancelledByTheBan = customer.nextConfirmed(Duration.ofHours(4));
        for (int missed = 0; missed < 3; missed++) {
            Booking noShow = customer.nextActive(Duration.ofMinutes(20));
            AttendanceFlows.of(context).noShow(noShow.venueAccountId(), noShow.bookingId());
        }
        BookingRow banned = booking(cancelledByTheBan.bookingId());
        assertThat(banned.terminalReason()).as("the Ban is in force").isEqualTo("USER_BANNED");
        assertThat(booking(expired.bookingId()).status()).isEqualTo("VENUE_RESPONSE_EXPIRED");

        anonymise(expired.customerId()).andExpect(status().isOk());

        assertCancelledByTheDeletion(expired, "VENUE_RESPONSE_EXPIRED");
        assertThat(booking(cancelledByTheBan.bookingId())).isEqualTo(banned);
    }

    // ------------------------------------------------------------------------------------- money, and who is told

    /** PCR-016 item 3: no refund, no charge and no ledger row; each booking's fee decision says NOT_APPLICABLE, 0. */
    @Test
    void noLedgerRowIsWrittenAndNoFeeMoves() throws Exception {
        OpenBookings open = openBookings();
        long ledgerRows = ledgerRows(open.customerId());

        anonymise(open.customerId()).andExpect(status().isOk());

        assertThat(ledgerRows(open.customerId())).isEqualTo(ledgerRows);
        for (Booking cancelled : open.all()) {
            assertThat(feeDecisions(cancelled)).containsExactly("NOT_APPLICABLE ACCOUNT_DELETED 0.00");
        }
    }

    /**
     * PCR-016 item 4: the venue gets the notice a Ban's cancellation sends, once per booking even when the outbox is
     * drained again, and one {@code BookingCancelled} - what its live screen refreshes from; the customer gets nothing.
     */
    @Test
    void theVenueIsToldOncePerBookingAndTheCustomerNever() throws Exception {
        OpenBookings open = openBookings();
        notifications.drain();
        List<List<String>> before = open.all().stream().map(b -> notifications.notifications(b.bookingId())).toList();
        long customerNotices = customerNotices(open.customerId());

        anonymise(open.customerId()).andExpect(status().isOk());
        notifications.drain();
        notifications.drain();

        for (int i = 0; i < open.all().size(); i++) {
            Booking cancelled = open.all().get(i);
            List<String> added = new ArrayList<>(notifications.notifications(cancelled.bookingId()));
            before.get(i).forEach(added::remove);
            assertThat(added).containsExactly("VENUE VENUE_BOOKING_AUTO_CANCELLED " + cancelled.venueId());
            assertThat(events(IntegrationEvents.BOOKING_CANCELLED, cancelled.bookingId())).singleElement().asString()
                    .contains("\"terminalReason\": \"ACCOUNT_DELETED\"", cancelled.venueId().toString());
        }
        assertThat(customerNotices(open.customerId())).as("the customer's inbox").isEqualTo(customerNotices);
    }

    // ------------------------------------------------------------------------------------ once, and all or nothing

    /** PCR-002, unchanged: a second anonymisation is 403 ACCOUNT_DELETED, and no booking is cancelled twice. */
    @Test
    void aSecondAnonymisationIsAccountDeletedAndCancelsNothingTwice() throws Exception {
        OpenBookings open = openBookings();
        anonymise(open.customerId()).andExpect(status().isOk());
        List<Object> before = everythingWrittenAbout(open);

        anonymise(open.customerId()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_DELETED"));

        assertThat(everythingWrittenAbout(open)).isEqualTo(before);
        for (Booking cancelled : open.all()) {
            assertThat(history(cancelled.bookingId())).extracting(HistoryRow::toStatus).as("cancelled once")
                    .containsOnlyOnce("CANCELLED");
        }
    }

    /**
     * One booking that cannot be cancelled cleanly (a data defect: its room is no longer held) stops the whole deletion:
     * the account keeps its personal data and every booking its state, so the Admin can try again once it is repaired.
     */
    @Test
    void aBookingThatCannotBeCancelledRollsTheWholeDeletionBack() throws Exception {
        BookingFlows.Customer customer = flows.customer();
        Booking confirmed = customer.nextConfirmed(Duration.ofHours(2));
        Booking broken = customer.nextPending(Duration.ZERO);
        VenueAnswerDb.reservationLost(reservations(broken.bookingId()).getFirst().id());

        anonymise(broken.customerId()).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").doesNotExist());

        assertThat(anonymisedAt(broken.customerId())).as("the account is not half deleted").isNull();
        assertThat(booking(broken.bookingId()).status()).isEqualTo("PENDING");
        assertThat(booking(confirmed.bookingId()).status()).isEqualTo("CONFIRMED");
        assertThat(reservations(confirmed.bookingId())).singleElement().matches(Reservation::active);
        for (Booking kept : List.of(confirmed, broken)) {
            assertThat(events(IntegrationEvents.BOOKING_CANCELLED, kept.bookingId())).isEmpty();
        }
    }

    /** The opposite defect: a missed request, which must hold nothing, still blocks its room. It is not freed quietly. */
    @Test
    void aMissedRequestThatStillHoldsItsRoomRollsTheWholeDeletionBack() throws Exception {
        Booking expired = expired(flows.customer(), Duration.ZERO);
        UUID room = reservations(expired.bookingId()).getFirst().id();
        VenueAnswerDb.withoutTriggers(jdbc -> jdbc.sql("""
                        UPDATE inventory.resource_reservation
                           SET active_flag = true, actual_reservation_release_at = NULL, release_reason = NULL
                         WHERE id = :id""")
                .param("id", room).update());

        anonymise(expired.customerId()).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").doesNotExist());

        assertThat(anonymisedAt(expired.customerId())).as("the account is not half deleted").isNull();
        assertThat(booking(expired.bookingId()).status()).isEqualTo("VENUE_RESPONSE_EXPIRED");
        VenueAnswerDb.reservationLost(room);                                      // no blocked room left behind
    }

    /**
     * The same from the other side: the bookings go through and a later part fails. Here the Tournament side is left out,
     * so the database refuses the commit itself ({@code tournament.assert_deleted_user_participant_cascade}), after all
     * four bookings were cancelled. Each is open again with its room and its jobs, and no event or fee decision is left.
     */
    @Test
    void aDeletionRefusedAtItsCommitLeavesEveryBookingOpen() {
        OpenBookings open = openBookings();
        UUID customer = open.customerId();
        TournamentFlows tournaments = TournamentFlows.of(context);
        UUID tournament = tournaments.openTournament();
        tournaments.join(customer, tournament);
        List<Object> before = everythingWrittenAbout(open);
        AtomicLong cancelledInside = new AtomicLong();

        Throwable refused = catchThrowable(() -> runner.run(TestCommands.under(CommandScope.admin(admin,
                CorrelationId.require(), LockSet.builder().users(customer).build()), command -> {
                    command.jdbc().sql("SELECT iam.anonymise_user(:user, 'Deletion request')")
                            .param("user", customer).query(UUID.class).single();
                    bean(AccountDeletionBookings.class).accountDeleted(command, customer);
                    cancelledInside.set(command.jdbc().sql("SELECT count(*) FROM booking.booking "
                                    + "WHERE customer_id = :customer AND terminal_reason = 'ACCOUNT_DELETED'")
                            .param("customer", customer).query(Long.class).single());
                    return null;
                })));

        assertThat(cancelledInside).as("cancelled before the refusal").hasValue(4);
        assertThat(refused).hasMessageContaining("Deleted/anonymised User must leave JOINED");
        assertThat(everythingWrittenAbout(open)).isEqualTo(before);
        assertThat(anonymisedAt(customer)).as("the account is not half deleted").isNull();
        assertThat(TournamentFlows.participant(tournament, customer)).isEqualTo("JOINED:");
        assertThat(jobStatus(BookingFlows.responseExpiryKey(open.pending().bookingId()))).isEqualTo("PENDING");
        assertThat(jobStatus(BookingFlows.expiredResolutionKey(open.expired().bookingId()))).isEqualTo("PENDING");
        assertThat(jobStatus(LateConfirmDb.t2(open.awaiting().bookingId()))).isEqualTo("PENDING");
        assertThat(jobStatus(BookingFlows.bookingStartKey(open.confirmed().bookingId()))).isEqualTo("PENDING");
    }

    // --------------------------------------------------------------------------------------------- at the same time

    /** The venue's Accept holds the customer's lock when the deletion starts: it wins, and the deletion cancels it. */
    @Test
    void anAcceptInFlightIsCancelledByTheDeletionThatWaitedForIt() throws Exception {
        Booking booking = flows.pending();

        deleteWhileInFlight(booking.customerId(), TestCommands.under(flows.scope(booking), command ->
                answers.accept(command, booking.bookingId(), booking.venueId(), booking.venueAccountId())));

        assertCancelledByTheDeletion(booking, "CONFIRMED");
        assertThat(history(booking.bookingId())).extracting(HistoryRow::toStatus)
                .containsExactly("PENDING", "CONFIRMED", "CANCELLED");
        assertThat(reservations(booking.bookingId())).noneMatch(Reservation::active);
    }

    /** The customer's own new booking commits while the deletion waits for it: it does not outlive the account. */
    @Test
    void aBookingCreatedWhileTheDeletionWaitsIsCancelledToo() throws Exception {
        OnlineBookingWorld world = OnlineBookingWorld.create();

        CreatedBooking created = deleteWhileInFlight(world.customer.id(), new CreateOnlineBookingCommand(
                world.request(world.start(), 60), world.entry(world.room), bean(OnlineCreationPredicate.class),
                bean(OnlineBookingStore.class), bean(ReservationLedger.class), bean(ScheduledJobs.class),
                bean(Outbox.class), bean(VenueContacts.class), bean(BookingFeePayments.class)));

        BookingRow row = booking(created.bookingId());
        assertThat(row.status()).isEqualTo("CANCELLED");
        assertThat(row.terminalReason()).isEqualTo("ACCOUNT_DELETED");
        assertThat(reservations(created.bookingId())).noneMatch(Reservation::active);
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    /** One customer's four open bookings, an hour long each, two hours apart in one room. */
    private record OpenBookings(Booking pending, Booking expired, Booking awaiting, Booking confirmed) {

        UUID customerId() {
            return pending.customerId();
        }

        List<Booking> all() {
            return List.of(pending, expired, awaiting, confirmed);
        }
    }

    private OpenBookings openBookings() {
        BookingFlows.Customer customer = flows.customer();
        return new OpenBookings(customer.nextPending(Duration.ZERO), expired(customer, Duration.ofHours(2)),
                customer.nextLateConfirmed(Duration.ofHours(4)), customer.nextConfirmed(Duration.ofHours(6)));
    }

    /** A request the venue did not answer in time: VENUE_RESPONSE_EXPIRED, its room released, its T6 waiting. */
    private Booking expired(BookingFlows.Customer customer, Duration later) {
        Booking booking = customer.nextPending(later);
        flows.expire(booking);
        return booking;
    }

    private ResultActions anonymise(UUID customerId) throws Exception {
        return mvc.perform(post("/api/v1/admin/users/{id}/anonymise", customerId)
                .header("Authorization", "Bearer " + tokens.issue(AuthSubjectType.ADMIN, admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Customer asked in the app\"}"));
    }

    private static void assertCancelledByTheDeletion(Booking booking, String from) {
        Instant at = anonymisedAt(booking.customerId());
        BookingRow row = booking(booking.bookingId());
        assertThat(row.status()).as(from).isEqualTo("CANCELLED");
        assertThat(row.terminalReason()).as(from).isEqualTo("ACCOUNT_DELETED");
        assertThat(row.terminalAt()).as("%s: the anonymisation's own instant", from).isNotNull().isEqualTo(at);
        assertThat(row.feeTreatment()).as(from).isEqualTo("NOT_APPLICABLE");
        assertThat(row.counted()).as("%s: its commitment is released", from).isFalse();
        HistoryRow last = history(booking.bookingId()).getLast();
        assertThat(last).isEqualTo(new HistoryRow(last.sequence(), at, from, "CANCELLED", "ACCOUNT_DELETED", "SYSTEM",
                null));
    }

    private static void assertReleasedByTheDeletion(Reservation reservation, String type, Instant at) {
        assertThat(reservation.type()).isEqualTo(type);
        assertThat(reservation.active()).isFalse();
        assertThat(reservation.releasedAt()).isEqualTo(at);
        assertThat(reservation.releaseReason()).isEqualTo("ACCOUNT_DELETED");
    }

    /** When the account was anonymised, or null. */
    private static Instant anonymisedAt(UUID customerId) {
        return OWNER.sql("SELECT anonymised_at FROM iam.user_account WHERE id = :id AND anonymised_at IS NOT NULL")
                .param("id", customerId).query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant)
                .orElse(null);
    }

    private static String jobStatus(String key) {
        return job(key).map(JobRow::status).orElse("no such job");
    }

    /** Points and Wallet ledger rows of the account. */
    private static long ledgerRows(UUID customerId) {
        return VenueAnswerDb.count("loyalty.points_transaction WHERE points_account_id = :id", customerId)
                + VenueAnswerDb.count("loyalty.wallet_transaction WHERE wallet_account_id = :id", customerId);
    }

    private static List<String> feeDecisions(Booking booking) {
        return OWNER.sql("""
                        SELECT treatment || ' ' || terminal_reason || ' ' || amount FROM loyalty.booking_fee_refund
                         WHERE booking_id = :id""")
                .param("id", booking.bookingId()).query(String.class).list();
    }

    /** The Tournament's status and how many rooms it holds. */
    private static String tournament(UUID tournamentId) {
        return OWNER.sql("SELECT status FROM tournament.tournament WHERE id = :id").param("id", tournamentId)
                .query(String.class).single() + " " + VenueAnswerDb.count("inventory.resource_reservation "
                + "WHERE tournament_id = :id AND active_flag", tournamentId);
    }

    private static long customerNotices(UUID customerId) {
        return VenueAnswerDb.count("notification.notification WHERE recipient_type = 'CUSTOMER' "
                + "AND recipient_id = :id", customerId);
    }

    private static List<Object> everythingWrittenAbout(OpenBookings open) {
        List<Object> written = new ArrayList<>();
        written.add(anonymisedAt(open.customerId()));
        written.add(ledgerRows(open.customerId()));
        for (Booking booking : open.all()) {
            written.add(booking(booking.bookingId()));
            written.add(history(booking.bookingId()));
            written.add(reservations(booking.bookingId()));
            written.add(VenueAnswerDb.outboxTypes(booking.bookingId()));
            written.add(feeDecisions(booking));
        }
        return written;
    }

    private <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    /**
     * Runs {@code first} up to its commit and holds it there, starts the deletion, waits until PostgreSQL shows the
     * deletion waiting behind it, then lets both finish: the order is fixed by the locks, never by timing.
     */
    private <R> R deleteWhileInFlight(UUID customerId, Command<R> first) throws Exception {
        HeldOpen<R> held = new HeldOpen<>(first);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<R> inFlight = pool.submit(() -> {
                try (CorrelationId.Scope ignored = CorrelationId.open(CorrelationId.generate())) {
                    return runner.run(held);
                }
            });
            LockWaits.await(held.reached, TIMEOUT, inFlight, "the command in flight");
            Future<Integer> deletion = pool.submit(
                    () -> anonymise(customerId).andReturn().getResponse().getStatus());
            LockWaits.awaitBlockedBy(held.pid, deletion, TIMEOUT);
            held.release.countDown();
            R result = inFlight.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertThat(deletion.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(200);
            return result;
        } finally {
            held.release.countDown();
            pool.shutdownNow();
        }
    }

    /** The real command, its transaction kept open - with every lock it took - until {@link #release}. */
    private static final class HeldOpen<R> implements Command<R> {

        private final Command<R> command;
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile int pid;

        private HeldOpen(Command<R> command) {
            this.command = command;
        }

        @Override
        public EligibilityCategory eligibilityCategory() {
            return command.eligibilityCategory();
        }

        @Override
        public CommandScope scope() {
            return command.scope();
        }

        @Override
        public R execute(CommandContext context) {
            R result = command.execute(context);
            pid = LockWaits.backendPid(context);
            reached.countDown();
            try {
                assertThat(release.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).as("released in time").isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return result;
        }
    }
}
