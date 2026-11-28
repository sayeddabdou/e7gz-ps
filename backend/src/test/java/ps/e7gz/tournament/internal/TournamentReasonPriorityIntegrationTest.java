package ps.e7gz.tournament.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.common.codes.TournamentTerminalReason;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.support.fixtures.TrustStates;
import ps.e7gz.tournament.api.TournamentCascades.ResourceLoss;
import ps.e7gz.tournament.internal.TournamentApprovalIntegrationTest.Backdate;
import ps.e7gz.tournament.internal.TournamentParticipantsIntegrationTest.Shift;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.Db;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;

/**
 * E7-90 (S6-P2) - the roadmap's Phase 6 exit proof (arch 14 section 7): <b>every tournament reason is prioritised
 * correctly</b>. FR-TRN-31 (arch 06 section 3.2): where causes compete, exactly one reason is stored, by
 * <b>1.</b> RESOURCE_OWNER_REVIEW_REQUIRED, <b>2.</b> RESOURCE_EMERGENCY_OUTAGE, <b>3.</b> EMERGENCY_CLOSURE,
 * <b>4.</b> VENUE_ACCOUNT_DISABLED, <b>5.</b> MINIMUM_PARTICIPANTS_NOT_REACHED, <b>6.</b> CREATOR_VERIFIED_STATUS_REVOKED,
 * <b>7.</b> an explicit actor's cancellation.
 *
 * <ul>
 *   <li><b>The resolver, every pair</b> ({@link #resolverCases()}): for each live state, every cause that can be in
 *       force there, alone and in every pair, planted past its triggers as history - the database's resolver
 *       ({@code tournament.highest_current_cancellation_reason}, which every cancelling write is checked against)
 *       names the higher one. Which causes can meet in which state follows FRS section 2.2: the Venue Account disable
 *       only while pending (FR-TRN-18), the minimum only at the checkpoint (FR-TRN-13), the Verified Player revocation
 *       only before the checkpoint's confirmation (FR-TRN-20), and an ACTIVE Tournament's resource causes only once no
 *       operational room is left (FR-TRN-27).</li>
 *   <li><b>The real competitions</b>: the ones the product can actually produce, end to end - two rooms of an ACTIVE
 *       Tournament lost to different causes; a cause arriving after a boundary is due but before its worker ran (the
 *       boundary is decided first, as of its own instant: FR-AVL-15, arch 08 section 2.2); an actor's cancellation
 *       against a condition in force (rank 7 never wins).</li>
 * </ul>
 */
class TournamentReasonPriorityIntegrationTest extends TournamentScenarioTest {

    // ------------------------------------------------------------------------------------------------ the resolver

    /** A cause in force, with its FR-TRN-31 rank. */
    enum Cause {
        OWNER_REVIEW(1, TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED),
        RESOURCE_EMERGENCY(2, TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE),
        VENUE_EMERGENCY(3, TournamentTerminalReason.EMERGENCY_CLOSURE),
        VENUE_ACCOUNT_DISABLED(4, TournamentTerminalReason.VENUE_ACCOUNT_DISABLED),
        BELOW_MINIMUM(5, TournamentTerminalReason.MINIMUM_PARTICIPANTS_NOT_REACHED),
        CREATOR_REVOKED(6, TournamentTerminalReason.CREATOR_VERIFIED_STATUS_REVOKED);

        final int rank;
        final TournamentTerminalReason reason;

        Cause(int rank, TournamentTerminalReason reason) {
            this.rank = rank;
            this.reason = reason;
        }
    }

    record Case(TournamentStatus state, List<Cause> causes, TournamentTerminalReason expected) {

        @Override
        public String toString() {
            return state + " with " + (causes.isEmpty() ? "no cause" : causes.stream().map(Enum::name)
                    .collect(Collectors.joining(" + "))) + " -> " + (expected == null ? "none" : expected);
        }
    }

    /** FRS section 2.2: the causes that can be in force in each live state. */
    private static final Map<TournamentStatus, List<Cause>> POSSIBLE = new LinkedHashMap<>();

    static {
        POSSIBLE.put(TournamentStatus.PENDING_VENUE_APPROVAL, List.of(Cause.OWNER_REVIEW, Cause.RESOURCE_EMERGENCY,
                Cause.VENUE_EMERGENCY, Cause.VENUE_ACCOUNT_DISABLED, Cause.CREATOR_REVOKED));
        POSSIBLE.put(TournamentStatus.WAITING_FOR_PLAYERS, List.of(Cause.OWNER_REVIEW, Cause.RESOURCE_EMERGENCY,
                Cause.VENUE_EMERGENCY, Cause.BELOW_MINIMUM, Cause.CREATOR_REVOKED));
        POSSIBLE.put(TournamentStatus.CONFIRMED, List.of(Cause.OWNER_REVIEW, Cause.RESOURCE_EMERGENCY,
                Cause.VENUE_EMERGENCY));
        POSSIBLE.put(TournamentStatus.ACTIVE, List.of(Cause.OWNER_REVIEW, Cause.RESOURCE_EMERGENCY,
                Cause.VENUE_EMERGENCY));
    }

    /** For each live state: no cause, each cause alone, and every pair - the higher rank expected. */
    static List<Case> resolverCases() {
        List<Case> cases = new ArrayList<>();
        POSSIBLE.forEach((state, causes) -> {
            cases.add(new Case(state, List.of(), null));
            for (int i = 0; i < causes.size(); i++) {
                cases.add(new Case(state, List.of(causes.get(i)), causes.get(i).reason));
                for (int j = i + 1; j < causes.size(); j++) {
                    List<Cause> pair = List.of(causes.get(i), causes.get(j));
                    cases.add(new Case(state, pair,
                            pair.stream().min(Comparator.comparingInt(c -> c.rank)).orElseThrow().reason));
                }
            }
        });
        return cases;
    }

    @Test
    void theStatesCauseListsAreTheFrozenOrder() {
        assertThat(Cause.values()).extracting(c -> c.rank).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(resolverCases()).hasSize(4 + (5 + 10) + (5 + 10) + (3 + 3) + (3 + 3));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resolverCases")
    void theResolverNamesTheHigherCause(Case k) {
        World w = world();
        UUID id = tournamentIn(k.state(), w, k.causes().contains(Cause.BELOW_MINIMUM));

        plant(w, id, k);

        assertThat(resolve(id, k.state())).isEqualTo(k.expected() == null ? null : k.expected().name());
    }

    /** FR-TRN-27: an ACTIVE Tournament with one operational room left has no resource cause, whatever hit the other. */
    @Test
    void anActiveTournamentWithARoomLeftHasNoResourceCause() {
        World w = world();
        UUID id = active(w);
        Instant at = TrustStates.dbNow().minus(Duration.ofHours(1));
        plantOwnerReview(w.rooms().get(0), at);

        assertThat(resolve(id, TournamentStatus.ACTIVE)).isNull();

        plantResourceEmergency(w, w.rooms().get(1), at, startAt(id).plus(Duration.ofHours(3)));
        assertThat(resolve(id, TournamentStatus.ACTIVE)).isEqualTo("RESOURCE_OWNER_REVIEW_REQUIRED");
    }

    // ------------------------------------------------------------------------------------------------ real: ACTIVE

    /** An ACTIVE Tournament loses one room to an Owner Review, then its last to an outage: the Owner Review (1) wins. */
    @Test
    void anOwnerReviewOnOneRoomOutranksTheOutageOnTheLast() throws Exception {
        World w = world();
        UUID id = active(w);
        assertThat(ownerReviewHandedOver(id, w.rooms().get(0))).isEqualTo(ResourceLoss.CONTINUES);

        outage(w, w.rooms().get(1), TrustStates.dbNow().plus(Duration.ofHours(1)));

        assertCancelled(id, "ACTIVE", TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED);
    }

    /** The other way round: an outage first, the last room to an Owner Review - still the Owner Review (1). */
    @Test
    void anOwnerReviewOnTheLastRoomOutranksTheOutageOnTheOther() throws Exception {
        World w = world();
        UUID id = active(w);
        outage(w, w.rooms().get(0), TrustStates.dbNow().plus(Duration.ofHours(1)));
        assertThat(Db.tournament(id).status()).isEqualTo("ACTIVE");

        assertThat(ownerReviewHandedOver(id, w.rooms().get(1))).isEqualTo(ResourceLoss.CANCELLED);

        assertCancelled(id, "ACTIVE", TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED);
    }

    /**
     * An ACTIVE Tournament that lost one room to an outage and still has the other is not under a resource cause, so a
     * Venue Emergency Closure (3) cancels it as EMERGENCY_CLOSURE - the outage (2) does not count while a room is left.
     */
    @Test
    void aVenueClosureWinsWhileAnActiveTournamentStillHasARoom() throws Exception {
        World w = world();
        UUID id = active(w);
        outage(w, w.rooms().get(0), TrustStates.dbNow().plus(Duration.ofHours(1)));

        venueClosure(w, id);

        assertCancelled(id, "ACTIVE", TournamentTerminalReason.EMERGENCY_CLOSURE);
    }

    // ------------------------------------------------------------------------------------------------ real: overdue

    /**
     * The checkpoint is due (7 Active Participants) but its worker has not run when the Venue declares an Emergency
     * Closure. The checkpoint owns the next transition and is decided as of checkpointAt, when no Emergency was in
     * force: MINIMUM_PARTICIPANTS_NOT_REACHED (5), not the later EMERGENCY_CLOSURE (3). The declaration itself succeeds.
     */
    @Test
    void anOverdueCheckpointIsDecidedBeforeAVenueClosure() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 7);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        venueClosure(w, id);

        assertCancelled(id, "WAITING_FOR_PLAYERS", TournamentTerminalReason.MINIMUM_PARTICIPANTS_NOT_REACHED);
    }

    /**
     * As above with 8 Active Participants: the overdue checkpoint confirms it as of checkpointAt, then the Closure
     * cancels the CONFIRMED Tournament - two history rows, in that order.
     */
    @Test
    void anOverdueCheckpointConfirmsBeforeAVenueClosureCancels() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        venueClosure(w, id);

        List<Db.HistoryRow> history = Db.history(id);
        assertThat(history.get(history.size() - 2).to()).isEqualTo("CONFIRMED");
        assertCancelled(id, "CONFIRMED", TournamentTerminalReason.EMERGENCY_CLOSURE);
    }

    /** The start is due but not run when the Venue declares a Closure: it starts as of startAt, then is cancelled. */
    @Test
    void anOverdueStartIsDecidedBeforeAVenueClosure() throws Exception {
        World w = world();
        UUID id = confirmed(w);
        Shift.pastStart(id, Duration.ofMinutes(2));

        venueClosure(w, id);

        List<Db.HistoryRow> history = Db.history(id);
        assertThat(history.get(history.size() - 2).to()).isEqualTo("ACTIVE");
        assertCancelled(id, "ACTIVE", TournamentTerminalReason.EMERGENCY_CLOSURE);
    }

    /** The approval window has passed but T7 has not run when the Venue declares a Closure: the timeout wins. */
    @Test
    void anOverdueApprovalExpiryIsDecidedBeforeAVenueClosure() throws Exception {
        World w = world();
        UUID id = pending(w);
        Backdate.by(id, Duration.ofMinutes(11));

        venueClosure(w, id);

        assertCancelled(id, "PENDING_VENUE_APPROVAL", TournamentTerminalReason.VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME);
    }

    /**
     * The approval window has passed but T7 has not run when the Platform Admin disables the Venue Account: the request
     * had already expired at its deadline, so it ends VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME (FR-TRN-10), not
     * VENUE_ACCOUNT_DISABLED (the disable came after). The disable itself succeeds.
     */
    @Test
    void anOverdueApprovalExpiryIsDecidedBeforeAVenueAccountDisable() {
        World w = world();
        UUID id = pending(w);
        Backdate.by(id, Duration.ofMinutes(11));

        disable(w);

        assertCancelled(id, "PENDING_VENUE_APPROVAL", TournamentTerminalReason.VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME);
    }

    /** A room lost to an outage after an overdue checkpoint (7 players): the checkpoint, as of checkpointAt, wins. */
    @Test
    void anOverdueCheckpointIsDecidedBeforeAnOutage() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 7);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        outage(w, w.rooms().getFirst(), startAt(id).plus(Duration.ofHours(1)));

        assertCancelled(id, "WAITING_FOR_PLAYERS", TournamentTerminalReason.MINIMUM_PARTICIPANTS_NOT_REACHED);
    }

    /** With 8 players the overdue checkpoint confirms as of checkpointAt, then the outage cancels the CONFIRMED one. */
    @Test
    void anOverdueCheckpointConfirmsBeforeAnOutageCancels() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        outage(w, w.rooms().getFirst(), startAt(id).plus(Duration.ofHours(1)));

        List<Db.HistoryRow> history = Db.history(id);
        assertThat(history.get(history.size() - 2).to()).isEqualTo("CONFIRMED");
        assertCancelled(id, "CONFIRMED", TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE);
    }

    /**
     * An Owner Review entered (at the end of an outage on another window) while a checkpoint with 8 players is overdue:
     * the checkpoint confirms first, against the room as it was, then the review cancels the CONFIRMED Tournament.
     */
    @Test
    void anOverdueCheckpointConfirmsBeforeAnOwnerReviewCancels() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        ownerReviewAtTheEndOfAnOutage(w, w.rooms().getFirst());

        List<Db.HistoryRow> history = Db.history(id);
        assertThat(history.get(history.size() - 2).to()).isEqualTo("CONFIRMED");
        assertCancelled(id, "CONFIRMED", TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED);
    }

    // ------------------------------------------------------------------------------------------------ in force at a boundary

    /**
     * PO decision F3 (27 Nov 2026), FR-TRN-15, FR-TRN-16: a Resource Emergency in force at the checkpoint fails it even
     * though it is expected to end before the start - CANCELLED / RESOURCE_EMERGENCY_OUTAGE by the real deadline worker,
     * as of checkpointAt, holds released. (Before v1.1.48 the checkpoint could neither confirm nor cancel.) The outage
     * and its selling block are planted as the history a declaration an hour earlier leaves: a Tournament cannot be made
     * with its checkpoint less than an hour away.
     */
    @Test
    void aShortOutageInForceAtTheCheckpointCancelsIt() {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Instant checkpoint = Shift.pastCheckpoint(id, Duration.ofMinutes(1));
        plantInForce(w, w.rooms().getFirst(), checkpoint.minus(Duration.ofMinutes(30)),
                checkpoint.plus(Duration.ofMinutes(30)), "ACTIVE");

        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + id)).isTrue();

        assertCancelled(id, "WAITING_FOR_PLAYERS", TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE);
        assertThat(Db.holds(id)).filteredOn(hold -> hold.type().equals("TOURNAMENT_HOLD"))
                .allSatisfy(hold -> assertThat(hold.releasedAt()).isEqualTo(checkpoint));
    }

    /** As above for a Venue Emergency in force at the checkpoint: EMERGENCY_CLOSURE. */
    @Test
    void aShortVenueEmergencyInForceAtTheCheckpointCancelsIt() {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Instant checkpoint = Shift.pastCheckpoint(id, Duration.ofMinutes(1));
        plantInForce(w, null, checkpoint.minus(Duration.ofMinutes(30)), checkpoint.plus(Duration.ofMinutes(30)),
                "ACTIVE");

        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + id)).isTrue();

        assertCancelled(id, "WAITING_FOR_PLAYERS", TournamentTerminalReason.EMERGENCY_CLOSURE);
    }

    /**
     * FR-TRN-17: an outage past its expected end but never ended (AWAITING_CONFIRMATION) is still in force at the
     * start: the start cancels the CONFIRMED Tournament before gameplay - RESOURCE_EMERGENCY_OUTAGE.
     */
    @Test
    void anOutageAwaitingConfirmationAtTheStartCancelsIt() {
        World w = world();
        UUID id = confirmed(w);
        Instant start = Shift.pastStart(id, Duration.ofMinutes(1));
        plantInForce(w, w.rooms().getFirst(), start.minus(Duration.ofMinutes(40)), start.minus(Duration.ofMinutes(10)),
                "AWAITING_CONFIRMATION");

        assertThat(due.fire(Tournaments.START + ":" + id)).isTrue();

        assertCancelled(id, "CONFIRMED", TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE);
    }

    /**
     * A short outage declared after the checkpoint was due (its worker late) and not reaching the Tournament: the
     * declaration decides the checkpoint first, as of checkpointAt when nothing was in force - CONFIRMED - and only then
     * writes its selling block; the Tournament stays CONFIRMED. (Before E7-90 the late worker's confirmation was refused
     * by that block.)
     */
    @Test
    void aShortOutageDeclaredAfterADueCheckpointLetsItConfirm() throws Exception {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(2));

        outage(w, w.rooms().getFirst(), TrustStates.dbNow().plus(Duration.ofMinutes(30)));

        assertThat(Db.tournament(id).status()).isEqualTo("CONFIRMED");
        assertThat(Db.history(id).getLast().from()).isEqualTo("WAITING_FOR_PLAYERS");
    }

    // ------------------------------------------------------------------------------------------------ rank 7

    /**
     * Rank 7 never wins: with an Owner Review in force on a room (planted, as if its cascade had not reached the
     * Tournament yet), the Creator's, the Venue's and the Admin's cancellations are refused and nothing changes - the
     * condition's cascade owns the outcome (TournamentCancellation, FR-TRN-31).
     */
    @Test
    void anActorsCancellationNeverOverridesACondition() {
        World w = world();
        UUID id = waitingPlayerHosted(w);
        plantOwnerReview(w.rooms().getFirst(), TrustStates.dbNow().minus(Duration.ofMinutes(1)));

        assertUnchanged(id, "WAITING_FOR_PLAYERS", () -> cancellation.cancelByCreator(w.creator().id(), id),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
        assertUnchanged(id, "WAITING_FOR_PLAYERS", () -> cancellation.cancelByVenue(w.account().id(), id, null),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
        assertUnchanged(id, "WAITING_FOR_PLAYERS", () -> cancellation.cancelByAdmin(admin, id, "Duplicate listing"),
                ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** A fresh Tournament in {@code state}; WAITING is moved past its checkpoint with nobody joined for the minimum. */
    private UUID tournamentIn(TournamentStatus state, World w, boolean belowMinimumAtCheckpoint) {
        return switch (state) {
            case PENDING_VENUE_APPROVAL -> pending(w);
            case WAITING_FOR_PLAYERS -> {
                UUID id = waitingPlayerHosted(w);
                if (belowMinimumAtCheckpoint) {
                    Shift.pastCheckpoint(id, Duration.ofMinutes(1));        // due, its worker not run
                }
                yield id;
            }
            case CONFIRMED -> confirmed(w);
            case ACTIVE -> active(w);
            default -> throw new IllegalArgumentException(state.name());
        };
    }

    /**
     * Plants each cause as history an hour old - in force at now and at any due boundary - overlapping the Tournament.
     * In an ACTIVE Tournament a resource cause takes both rooms (one each when both resource causes are planted), so no
     * operational room is left.
     */
    private void plant(World w, UUID id, Case k) {
        Instant at = TrustStates.dbNow().minus(Duration.ofHours(1));
        Instant until = startAt(id).plus(Duration.ofHours(3));
        boolean active = k.state() == TournamentStatus.ACTIVE;
        boolean both = k.causes().contains(Cause.OWNER_REVIEW) && k.causes().contains(Cause.RESOURCE_EMERGENCY);
        for (Cause cause : k.causes()) {
            switch (cause) {
                case OWNER_REVIEW -> {
                    plantOwnerReview(w.rooms().get(0), at);
                    if (active && !both) {
                        plantOwnerReview(w.rooms().get(1), at);
                    }
                }
                case RESOURCE_EMERGENCY -> {
                    plantResourceEmergency(w, w.rooms().get(1), at, until);
                    if (active && !both) {
                        plantResourceEmergency(w, w.rooms().get(0), at, until);
                    }
                }
                case VENUE_EMERGENCY -> plantVenueEmergency(w, at, until);
                case VENUE_ACCOUNT_DISABLED -> plantDisabled(w, at);
                case BELOW_MINIMUM -> { }                                   // nobody joined, the checkpoint passed
                case CREATOR_REVOKED -> plantRevoked(w.creator().id(), at);
                default -> throw new IllegalArgumentException(cause.name());
            }
        }
    }

    /**
     * An Emergency declared at {@code at}, expected to end at {@code until}, still unresolved ({@code status}), with its
     * active selling block - on {@code room}, or the whole Venue when {@code room} is null - past the triggers.
     */
    private static void plantInForce(World w, UUID room, Instant at, Instant until, String status) {
        UUID emergency = UUID.randomUUID();
        Shift.withoutTriggers(jdbc -> {
            jdbc.sql("""
                            INSERT INTO operations.emergency (id, scope, venue_id, resource_id, status, declared_at,
                                                              expected_end_at, declared_period, reason)
                            VALUES (:id, :scope, :venue, :room, :status, :at, :until, tstzrange(:at, :until, '[)'),
                                    'Overheating')""")
                    .param("id", emergency).param("scope", room == null ? "VENUE" : "RESOURCE")
                    .param("venue", w.venue().id()).param("room", room).param("status", status)
                    .param("at", utc(at)).param("until", utc(until)).update();
            if (room == null) {
                jdbc.sql("""
                                INSERT INTO venue.venue_selling_block (id, venue_id, cause, emergency_id, active,
                                                                       started_at)
                                VALUES (gen_random_uuid(), :venue, 'EMERGENCY', :id, true, :at)""")
                        .param("venue", w.venue().id()).param("id", emergency).param("at", utc(at)).update();
            } else {
                jdbc.sql("""
                                INSERT INTO resource.resource_selling_block (id, resource_id, cause, emergency_id, active,
                                                                             started_at)
                                VALUES (gen_random_uuid(), :room, 'EMERGENCY', :id, true, :at)""")
                        .param("room", room).param("id", emergency).param("at", utc(at)).update();
            }
        });
    }

    private static String resolve(UUID id, TournamentStatus from) {
        return OWNER.sql("SELECT tournament.highest_current_cancellation_reason(:id, :from, clock_timestamp())")
                .param("id", id).param("from", from.name()).query(String.class).optional().orElse(null);
    }

    private static void plantOwnerReview(UUID room, Instant at) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO operations.owner_review (id, resource_id, entered_at, entry_cause, correlation_id)
                        VALUES (gen_random_uuid(), :room, :at, 'ROLLING_MAINTENANCE_LIMIT', gen_random_uuid())""")
                .param("room", room).param("at", utc(at)).update());
    }

    private static void plantResourceEmergency(World w, UUID room, Instant at, Instant until) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO operations.emergency (id, scope, venue_id, resource_id, status, declared_at,
                                                          expected_end_at, declared_period, reason)
                        VALUES (gen_random_uuid(), 'RESOURCE', :venue, :room, 'ACTIVE', :at, :until,
                                tstzrange(:at, :until, '[)'), 'Overheating')""")
                .param("venue", w.venue().id()).param("room", room).param("at", utc(at))
                .param("until", utc(until)).update());
    }

    private static void plantVenueEmergency(World w, Instant at, Instant until) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO operations.emergency (id, scope, venue_id, resource_id, status, declared_at,
                                                          expected_end_at, declared_period, reason)
                        VALUES (gen_random_uuid(), 'VENUE', :venue, NULL, 'ACTIVE', :at, :until,
                                tstzrange(:at, :until, '[)'), 'Power cut')""")
                .param("venue", w.venue().id()).param("at", utc(at)).param("until", utc(until)).update());
    }

    private void plantDisabled(World w, Instant at) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO iam.venue_account_restriction_interval (id, venue_id, disabled_at, source,
                                                                            admin_id, reason, correlation_id)
                        VALUES (gen_random_uuid(), :venue, :at, 'ADMIN', :admin, 'Support ticket 90',
                                gen_random_uuid())""")
                .param("venue", w.venue().id()).param("at", utc(at)).param("admin", admin).update());
    }

    private void plantRevoked(UUID userId, Instant at) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO trust.verified_player_transition (id, user_id, transition_id, from_status, to_status,
                                                                      occurred_at, cause, admin_id)
                        VALUES (gen_random_uuid(), :user, gen_random_uuid(), 'VERIFIED', 'REVOKED', :at, 'ADMIN',
                                :admin)""")
                .param("user", userId).param("at", utc(at)).param("admin", admin).update());
    }

    /** CANCELLED with {@code reason}, from {@code from}, by SYSTEM, every hold released and no timer left. */
    private static void assertCancelled(UUID id, String from, TournamentTerminalReason reason) {
        assertThat(Db.tournament(id).status()).isEqualTo("CANCELLED");
        assertThat(Db.tournament(id).terminalReason()).isEqualTo(reason.name());
        Db.HistoryRow last = Db.history(id).getLast();
        assertThat(last.from()).isEqualTo(from);
        assertThat(last.reason()).isEqualTo(reason.name());
        assertThat(last.actorType()).isEqualTo("SYSTEM");
        assertThat(Db.holds(id)).allSatisfy(hold -> assertThat(hold.active()).isFalse());
        assertThat(Db.liveJobs(id)).isEmpty();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
