package ps.e7gz.tournament.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.support.fixtures.Fixtures.aUser;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ps.e7gz.common.codes.TournamentParticipantIneligibleReason;
import ps.e7gz.common.codes.TournamentParticipantStatus;
import ps.e7gz.common.codes.TournamentResourceRemovalCause;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.common.codes.TournamentTerminalReason;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.support.fixtures.TrustStates;
import ps.e7gz.tournament.api.TournamentCascades.ResourceLoss;
import ps.e7gz.tournament.internal.TournamentApprovalIntegrationTest.Backdate;
import ps.e7gz.tournament.internal.TournamentParticipantsIntegrationTest.Shift;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.Db;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.TestCommand;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;
import ps.e7gz.trust.BanFixtures;

/**
 * E7-90 (S6-P2) - the roadmap's Phase 6 exit proof (arch 14 section 7): <b>every tournament reason is reachable</b>.
 * Each row of {@link #tournamentPaths()} is one line of the Tournament transition matrix (FRS section 2.2, arch 06
 * sections 3.1 and 3.3) - every allowed {@code from -> to (reason)} - and is driven end to end on a fresh Venue through
 * the real commands, HTTP routes and deadline worker; nothing here writes a Tournament's state. Raw SQL only plants a
 * <i>cause</i> the way the engine's own tests do (a passed deadline, an over-threshold maintenance history) or moves a
 * Tournament's instants back ({@link Shift}, {@link Backdate}). {@link #participantPaths()} does the same for the
 * Participant statuses and causes (FR-TRN-12, FR-TRN-13, PCR-001, ADR-023).
 *
 * <p>{@link #theTablesReachEveryStatusAndEveryReason} keeps the tables exhaustive: every value of the closed lists
 * must have a path ({@code ClosedValueParityTest} already proves the Java enums equal the database {@code CHECK}s).
 * The forbidden transitions of the same matrix are refused and change nothing (section "forbidden paths").
 *
 * <p>PO decision 27 Nov 2026 (E7-90): every allowed path, not each value once; a WAITING_FOR_PLAYERS Tournament is not
 * changed by a Venue Account disable (FRS section 2.2 has no row for it; as its CONFIRMED and ACTIVE rows, FR-VEN-10).
 */
class TournamentReachabilityIntegrationTest extends TournamentScenarioTest {

    // ------------------------------------------------------------------------------------------------ the tables

    /** One line of FRS section 2.2: {@code from} ({@code null} for a creation) to {@code to}, by {@code actor}. */
    record Path(TournamentStatus from, TournamentStatus to, TournamentTerminalReason reason, String actor,
                Drive drive) {

        @Override
        public String toString() {
            return (from == null ? "(new)" : from) + " -> " + to + (reason == null ? "" : " " + reason) + " by "
                    + actor;
        }
    }

    /** Drives a fresh Tournament along its path; returns its id. */
    @FunctionalInterface
    interface Drive {
        UUID run(TournamentReachabilityIntegrationTest test) throws Exception;
    }

    static final TournamentStatus PENDING = TournamentStatus.PENDING_VENUE_APPROVAL;
    static final TournamentStatus WAITING = TournamentStatus.WAITING_FOR_PLAYERS;
    static final TournamentStatus CONFIRMED = TournamentStatus.CONFIRMED;
    static final TournamentStatus ACTIVE = TournamentStatus.ACTIVE;
    static final TournamentStatus COMPLETED = TournamentStatus.COMPLETED;
    static final TournamentStatus REJECTED = TournamentStatus.REJECTED;
    static final TournamentStatus CANCELLED = TournamentStatus.CANCELLED;

    /** FRS section 2.2, row by row (arch 06 sections 3.1, 3.3, 3.5, 3.6). */
    static List<Path> tournamentPaths() {
        return List.of(
                // creation
                new Path(null, PENDING, null, "CUSTOMER", t -> t.pending(t.world())),
                new Path(null, WAITING, null, "VENUE", t -> t.waitingVenueHosted(t.world())),
                // PENDING_VENUE_APPROVAL
                new Path(PENDING, WAITING, null, "VENUE", t -> t.waitingPlayerHosted(t.world())),
                new Path(PENDING, REJECTED, TournamentTerminalReason.VENUE_REJECTED_TOURNAMENT, "VENUE", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.approval.reject(w.account().id(), id);
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME,
                        "SYSTEM", t -> {
                            UUID id = t.pending(t.world());
                            Backdate.by(id, Duration.ofMinutes(11));
                            assertThat(t.due.fire(Tournaments.APPROVAL_EXPIRY + ":" + id)).isTrue();
                            return id;
                        }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.VENUE_ACCOUNT_DISABLED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.disable(w);
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.CREATOR_CANCELLED, "CUSTOMER", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.cancellation.cancelByCreator(w.creator().id(), id);
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.CREATOR_VERIFIED_STATUS_REVOKED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.revoke(w.creator().id());
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.EMERGENCY_CLOSURE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.venueClosure(w, id);
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.outage(w, w.rooms().getFirst(), t.startAt(id).plus(Duration.ofHours(1)));
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.pending(w);
                    t.ownerReviewAtTheEndOfAnOutage(w, w.rooms().getFirst());
                    return id;
                }),
                new Path(PENDING, CANCELLED, TournamentTerminalReason.ADMIN_CANCELLED, "ADMIN", t -> {
                    UUID id = t.pending(t.world());
                    t.cancellation.cancelByAdmin(t.admin, id, "Duplicate listing");
                    return id;
                }),
                // WAITING_FOR_PLAYERS
                new Path(WAITING, CONFIRMED, null, "SYSTEM", t -> t.confirmed(t.world())),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.MINIMUM_PARTICIPANTS_NOT_REACHED, "SYSTEM", t -> {
                    UUID id = t.waitingVenueHosted(t.world());
                    t.joinN(id, 7);
                    Shift.pastCheckpoint(id, Duration.ofMinutes(1));
                    assertThat(t.due.fire(Tournaments.CHECKPOINT + ":" + id)).isTrue();
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.CREATOR_CANCELLED, "CUSTOMER", t -> {
                    World w = t.world();
                    UUID id = t.waitingPlayerHosted(w);
                    t.cancellation.cancelByCreator(w.creator().id(), id);
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.VENUE_CANCELLED, "VENUE", t -> {
                    World w = t.world();
                    UUID id = t.waitingVenueHosted(w);
                    t.cancellation.cancelByVenue(w.account().id(), id, null);
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.CREATOR_VERIFIED_STATUS_REVOKED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.waitingPlayerHosted(w);
                    t.revoke(w.creator().id());
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.EMERGENCY_CLOSURE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.waitingVenueHosted(w);
                    t.venueClosure(w, id);
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.waitingVenueHosted(w);
                    t.outage(w, w.rooms().getFirst(), t.startAt(id).plus(Duration.ofHours(1)));
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.waitingVenueHosted(w);
                    t.ownerReviewAtTheEndOfAnOutage(w, w.rooms().getFirst());
                    return id;
                }),
                new Path(WAITING, CANCELLED, TournamentTerminalReason.ADMIN_CANCELLED, "ADMIN", t -> {
                    UUID id = t.waitingVenueHosted(t.world());
                    t.cancellation.cancelByAdmin(t.admin, id, "Duplicate listing");
                    return id;
                }),
                // CONFIRMED
                new Path(CONFIRMED, ACTIVE, null, "SYSTEM", t -> t.active(t.world())),
                new Path(CONFIRMED, CANCELLED, TournamentTerminalReason.VENUE_CANCELLED, "VENUE", t -> {
                    World w = t.world();
                    t.ownerPin(w);
                    UUID id = t.confirmed(w);
                    t.cancellation.cancelByVenue(w.account().id(), id, OWNER_PIN);
                    return id;
                }),
                new Path(CONFIRMED, CANCELLED, TournamentTerminalReason.EMERGENCY_CLOSURE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.confirmed(w);
                    t.venueClosure(w, id);
                    return id;
                }),
                new Path(CONFIRMED, CANCELLED, TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.confirmed(w);
                    t.outage(w, w.rooms().getFirst(), t.startAt(id).plus(Duration.ofHours(1)));
                    return id;
                }),
                new Path(CONFIRMED, CANCELLED, TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.confirmed(w);
                    t.ownerReviewAtTheEndOfAnOutage(w, w.rooms().getFirst());
                    return id;
                }),
                new Path(CONFIRMED, CANCELLED, TournamentTerminalReason.ADMIN_CANCELLED, "ADMIN", t -> {
                    UUID id = t.confirmed(t.world());
                    t.cancellation.cancelByAdmin(t.admin, id, "Duplicate listing");
                    return id;
                }),
                // ACTIVE
                new Path(ACTIVE, COMPLETED, null, "SYSTEM", t -> {
                    UUID id = t.active(t.world());
                    Shift.pastEnd(id, Duration.ofMinutes(1));
                    assertThat(t.due.fire(Tournaments.COMPLETION + ":" + id)).isTrue();
                    return id;
                }),
                new Path(ACTIVE, CANCELLED, TournamentTerminalReason.TOURNAMENT_OPERATIONAL_TERMINATION, "VENUE", t -> {
                    World w = t.world();
                    t.ownerPin(w);
                    UUID id = t.active(w);
                    t.cancellation.terminate(w.account().id(), id, OWNER_PIN, "Power cut in the hall");
                    return id;
                }),
                new Path(ACTIVE, CANCELLED, TournamentTerminalReason.EMERGENCY_CLOSURE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.active(w);
                    t.venueClosure(w, id);
                    return id;
                }),
                new Path(ACTIVE, CANCELLED, TournamentTerminalReason.RESOURCE_EMERGENCY_OUTAGE, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.active(w);
                    Instant back = TrustStates.dbNow().plus(Duration.ofHours(1));
                    t.outage(w, w.rooms().get(0), back);
                    assertThat(Db.tournament(id).status()).as("one room left: it goes on").isEqualTo("ACTIVE");
                    t.outage(w, w.rooms().get(1), back);
                    return id;
                }),
                new Path(ACTIVE, CANCELLED, TournamentTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, "SYSTEM", t -> {
                    World w = t.world();
                    UUID id = t.active(w);
                    assertThat(t.ownerReviewHandedOver(id, w.rooms().get(0))).isEqualTo(ResourceLoss.CONTINUES);
                    assertThat(t.ownerReviewHandedOver(id, w.rooms().get(1))).isEqualTo(ResourceLoss.CANCELLED);
                    return id;
                }),
                new Path(ACTIVE, CANCELLED, TournamentTerminalReason.ADMIN_CANCELLED, "ADMIN", t -> {
                    UUID id = t.active(t.world());
                    t.cancellation.cancelByAdmin(t.admin, id, "Duplicate listing");
                    return id;
                }));
    }

    /** One Participant transition (FR-TRN-12, FR-TRN-13, arch 06 section 3.7): {@code STATUS:CAUSE} before and after. */
    record ParticipantPath(String from, String to, Arrange arrange, Act act) {

        @Override
        public String toString() {
            return (from == null ? "(none)" : from) + " -> " + to;
        }
    }

    record Subject(UUID tournamentId, UUID userId, World world, UUID banId) {
    }

    @FunctionalInterface
    interface Arrange {
        Subject run(TournamentReachabilityIntegrationTest test) throws Exception;
    }

    @FunctionalInterface
    interface Act {
        void run(TournamentReachabilityIntegrationTest test, Subject subject) throws Exception;
    }

    static List<ParticipantPath> participantPaths() {
        return List.of(
                new ParticipantPath(null, "JOINED:", t -> {
                    World w = t.world();
                    return new Subject(t.waitingVenueHosted(w), aUser().verified().create().id(), w, null);
                }, (t, s) -> t.participation.join(s.userId(), s.tournamentId())),
                new ParticipantPath("JOINED:", "LEFT:", TournamentReachabilityIntegrationTest::joined,
                        (t, s) -> t.participation.leave(s.userId(), s.tournamentId())),
                new ParticipantPath("LEFT:", "JOINED:", t -> {
                    Subject s = joined(t);
                    t.participation.leave(s.userId(), s.tournamentId());
                    return s;
                }, (t, s) -> t.participation.join(s.userId(), s.tournamentId())),
                new ParticipantPath("JOINED:", "REMOVED:", t -> {
                    World w = t.world();
                    UUID id = t.waitingPlayerHosted(w);
                    UUID player = aUser().verified().create().id();
                    t.participation.join(player, id);
                    return new Subject(id, player, w, null);
                }, (t, s) -> t.participation.remove(s.world().creator().id(), s.tournamentId(), s.userId())),
                new ParticipantPath("JOINED:", "INELIGIBLE:BAN", TournamentReachabilityIntegrationTest::joined,
                        (t, s) -> {
                            BanFixtures.ban(s.userId(), "ACTIVE", TrustStates.dbNow().minusSeconds(1),
                                    Duration.ofDays(1));
                            t.reconcileBans(s.userId());
                        }),
                new ParticipantPath("INELIGIBLE:BAN", "JOINED:", t -> {
                    Subject s = joined(t);
                    UUID ban = BanFixtures.ban(s.userId(), "ACTIVE", TrustStates.dbNow().minus(Duration.ofHours(1)),
                            Duration.ofDays(1));
                    t.reconcileBans(s.userId());
                    return new Subject(s.tournamentId(), s.userId(), s.world(), ban);
                }, (t, s) -> {
                    endBan(s.banId(), TrustStates.dbNow().minusSeconds(1));       // lifted before the start
                    t.reconcileBans(s.userId());
                }),
                new ParticipantPath("JOINED:", "INELIGIBLE:ACCOUNT_DELETED",
                        TournamentReachabilityIntegrationTest::joined, (t, s) -> t.delete(s.userId())),
                new ParticipantPath("INELIGIBLE:BAN", "INELIGIBLE:ACCOUNT_DELETED", t -> {
                    Subject s = joined(t);
                    BanFixtures.ban(s.userId(), "ACTIVE", TrustStates.dbNow().minusSeconds(1), Duration.ofDays(1));
                    t.reconcileBans(s.userId());
                    return s;
                }, (t, s) -> t.delete(s.userId())));
    }

    private static Subject joined(TournamentReachabilityIntegrationTest t) {
        World w = t.world();
        UUID id = t.waitingVenueHosted(w);
        UUID player = aUser().verified().create().id();
        t.participation.join(player, id);
        return new Subject(id, player, w, null);
    }

    // ------------------------------------------------------------------------------------------------ exhaustive

    /**
     * Arch 14 section 7: the tables reach every Tournament status, every terminal reason, every Participant status and
     * every Participant cause - adding a value to a closed list without a path to it fails here. No line is listed
     * twice, and a reason appears only on a transition into REJECTED or CANCELLED (ck_tournament_terminal_reason).
     */
    @Test
    void theTablesReachEveryStatusAndEveryReason() {
        List<Path> paths = tournamentPaths();
        Set<TournamentStatus> statuses = paths.stream().flatMap(p -> Stream.of(p.from(), p.to()))
                .filter(s -> s != null).collect(Collectors.toSet());
        assertThat(statuses).containsExactlyInAnyOrder(TournamentStatus.values());
        assertThat(paths.stream().map(Path::reason).filter(r -> r != null).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(TournamentTerminalReason.values());
        assertThat(paths).allSatisfy(p -> assertThat(p.reason() != null)
                .as("%s carries a reason exactly when it ends REJECTED or CANCELLED", p)
                .isEqualTo(p.to() == REJECTED || p.to() == CANCELLED));
        assertThat(paths.stream().map(Path::toString).distinct().count()).isEqualTo(paths.size());

        List<ParticipantPath> participants = participantPaths();
        Set<String> reached = new HashSet<>();
        participants.forEach(p -> {
            reached.add(p.to());
            if (p.from() != null) {
                reached.add(p.from());
            }
        });
        assertThat(reached.stream().map(s -> s.substring(0, s.indexOf(':'))).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(Arrays.stream(TournamentParticipantStatus.values()).map(Enum::name)
                        .toArray(String[]::new));
        assertThat(reached.stream().map(s -> s.substring(s.indexOf(':') + 1)).filter(c -> !c.isEmpty())
                .collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(Arrays.stream(TournamentParticipantIneligibleReason.values())
                        .map(Enum::name).toArray(String[]::new));
    }

    /**
     * Each line of FRS section 2.2 happens: the stored status and reason, the last history row (from, to, reason, the
     * actor type), and for an ended Tournament every hold released and no timer left.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("tournamentPaths")
    void everyAllowedTournamentPathHappens(Path path) throws Exception {
        UUID id = path.drive().run(this);

        Db.TournamentRow row = Db.tournament(id);
        assertThat(row.status()).isEqualTo(path.to().name());
        assertThat(row.terminalReason()).isEqualTo(path.reason() == null ? null : path.reason().name());
        Db.HistoryRow last = Db.history(id).getLast();
        assertThat(last.from()).isEqualTo(path.from() == null ? null : path.from().name());
        assertThat(last.to()).isEqualTo(path.to().name());
        assertThat(last.reason()).isEqualTo(row.terminalReason());
        assertThat(last.actorType()).isEqualTo(path.actor());
        if (path.to() == COMPLETED || path.to() == REJECTED || path.to() == CANCELLED) {
            assertThat(Db.holds(id)).isNotEmpty().allSatisfy(hold -> assertThat(hold.active()).isFalse());
            assertThat(Db.liveJobs(id)).isEmpty();
        } else {
            // FR-TRN-09: an Approval Hold on each room while pending, a Tournament Hold on each room from approval on
            String held = path.to() == PENDING ? "TOURNAMENT_APPROVAL_HOLD" : "TOURNAMENT_HOLD";
            assertThat(Db.holds(id)).filteredOn(Db.HoldRow::active).hasSize(2)
                    .allSatisfy(hold -> assertThat(hold.type()).isEqualTo(held));
        }
    }

    /** Each Participant transition happens: the row's status and cause before and after. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("participantPaths")
    void everyAllowedParticipantPathHappens(ParticipantPath path) throws Exception {
        Subject subject = path.arrange().run(this);
        assertThat(participantRow(subject.tournamentId(), subject.userId())).isEqualTo(path.from());

        path.act().run(this, subject);

        assertThat(participantRow(subject.tournamentId(), subject.userId())).isEqualTo(path.to());
        assertThat(Db.tournament(subject.tournamentId()).status()).isEqualTo("WAITING_FOR_PLAYERS");
    }

    // ------------------------------------------------------------------------------------------------ forbidden paths

    /** FRS section 2.2 "CONFIRMED - Creator tries to cancel - CONFIRMED" (FR-TRN-21): not through E7GZ. */
    @Test
    void theCreatorCannotCancelAConfirmedTournament() {
        World w = world();
        UUID id = waitingPlayerHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(1));
        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + id)).isTrue();

        assertUnchanged(id, "CONFIRMED", () -> cancellation.cancelByCreator(w.creator().id(), id),
                ApiErrorCode.DEADLINE_PASSED);
    }

    /** Only the Player Creator cancels as a Creator: a Venue-hosted Tournament has none, a stranger is not one. */
    @Test
    void nobodyButThePlayerCreatorCancelsAsTheCreator() {
        World w = world();
        UUID venueHosted = waitingVenueHosted(w);
        UUID stranger = aUser().verified().create().id();

        assertUnchanged(venueHosted, "WAITING_FOR_PLAYERS", () -> cancellation.cancelByCreator(stranger, venueHosted),
                ApiErrorCode.FORBIDDEN);
    }

    /** Arch 06 section 3.3: a Venue rejects a pending request, never cancels it; it rejects nothing else. */
    @Test
    void aVenueRejectsAPendingRequestButCancelsNone() {
        World w = world();
        UUID pending = pending(w);
        assertUnchanged(pending, "PENDING_VENUE_APPROVAL",
                () -> cancellation.cancelByVenue(w.account().id(), pending, null),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);

        approval.approve(w.account().id(), pending);
        assertUnchanged(pending, "WAITING_FOR_PLAYERS", () -> approval.reject(w.account().id(), pending),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
    }

    /** FR-TRN-23: an ACTIVE Tournament is ended by the Venue only through Operational Termination, never a cancel. */
    @Test
    void aVenueEndsAnActiveTournamentOnlyByOperationalTermination() {
        World w = world();
        ownerPin(w);
        UUID id = active(w);

        assertUnchanged(id, "ACTIVE", () -> cancellation.cancelByVenue(w.account().id(), id, OWNER_PIN),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
    }

    /** FR-TRN-23: Operational Termination is for an ACTIVE Tournament only. */
    @Test
    void operationalTerminationIsOnlyForAnActiveTournament() {
        World w = world();
        ownerPin(w);
        UUID waiting = waitingVenueHosted(w);

        assertUnchanged(waiting, "WAITING_FOR_PLAYERS",
                () -> cancellation.terminate(w.account().id(), waiting, OWNER_PIN, "Power cut"),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
        World other = world();
        ownerPin(other);
        UUID confirmed = confirmed(other);
        assertUnchanged(confirmed, "CONFIRMED",
                () -> cancellation.terminate(other.account().id(), confirmed, OWNER_PIN, "Power cut"),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
    }

    /** FRS section 2.2 "CONFIRMED - Venue cancels - Owner Password required" (FR-TRN-24). */
    @Test
    void aVenueCancelsAConfirmedTournamentOnlyWithTheOwnerPin() {
        World w = world();
        ownerPin(w);
        UUID id = confirmed(w);

        assertUnchanged(id, "CONFIRMED", () -> cancellation.cancelByVenue(w.account().id(), id, null),
                ApiErrorCode.OWNER_PASSWORD_REQUIRED);
    }

    /** Arch 06 section 3.6, FR-TRN-20: a revoked Creator's CONFIRMED and ACTIVE Tournaments remain. */
    @Test
    void aRevocationLeavesConfirmedAndActiveTournaments() throws Exception {
        World first = world();
        UUID creator = first.creator().id();
        UUID confirmed = waitingPlayerHosted(first);
        joinN(confirmed, 8);
        Shift.pastCheckpoint(confirmed, Duration.ofMinutes(1));
        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + confirmed)).isTrue();
        World second = worldFor(first.creator());                       // the same Creator, at another Venue
        UUID active = waitingPlayerHosted(second);
        joinN(active, 8);
        Shift.pastStart(active, Duration.ofSeconds(30));
        assertThat(due.fire(Tournaments.START + ":" + active)).isTrue();
        assertThat(Db.tournament(confirmed).status()).isEqualTo("CONFIRMED");
        assertThat(Db.tournament(active).status()).isEqualTo("ACTIVE");

        revoke(creator);

        assertThat(Db.tournament(confirmed).status()).isEqualTo("CONFIRMED");
        assertThat(Db.tournament(active).status()).isEqualTo("ACTIVE");
    }

    /**
     * FRS section 2.2 "Venue Account disabled alone, while operationally deliverable - no state change" for CONFIRMED
     * and ACTIVE, and (PO decision 27 Nov 2026) for WAITING_FOR_PLAYERS: it still takes players and its checkpoint
     * still decides it.
     */
    @Test
    void aVenueAccountDisableLeavesEveryApprovedTournament() {
        World waitingWorld = world();
        UUID waiting = waitingVenueHosted(waitingWorld);
        joinN(waiting, 7);
        World confirmedWorld = world();
        UUID confirmed = confirmed(confirmedWorld);
        World activeWorld = world();
        UUID active = active(activeWorld);

        disable(waitingWorld);
        disable(confirmedWorld);
        disable(activeWorld);

        assertThat(Db.tournament(waiting).status()).isEqualTo("WAITING_FOR_PLAYERS");
        assertThat(Db.tournament(confirmed).status()).isEqualTo("CONFIRMED");
        assertThat(Db.tournament(active).status()).isEqualTo("ACTIVE");
        joinN(waiting, 1);
        Shift.pastCheckpoint(waiting, Duration.ofMinutes(1));
        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + waiting)).isTrue();
        assertThat(Db.tournament(waiting).status()).isEqualTo("CONFIRMED");
    }

    /** FR-TRN-21: a Platform Admin cancels any non-completed Tournament - never one that has ended. */
    @Test
    void anAdminCannotCancelAnEndedTournament() {
        UUID completed = active(world());
        Shift.pastEnd(completed, Duration.ofMinutes(1));
        assertThat(due.fire(Tournaments.COMPLETION + ":" + completed)).isTrue();
        World w = world();
        UUID rejected = pending(w);
        approval.reject(w.account().id(), rejected);
        UUID cancelled = waitingVenueHosted(world());
        cancellation.cancelByAdmin(admin, cancelled, "Duplicate listing");

        assertUnchanged(completed, "COMPLETED", () -> cancellation.cancelByAdmin(admin, completed, "again"),
                ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
        assertUnchanged(rejected, "REJECTED", () -> cancellation.cancelByAdmin(admin, rejected, "again"),
                ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
        assertUnchanged(cancelled, "CANCELLED", () -> cancellation.cancelByAdmin(admin, cancelled, "again"),
                ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
    }

    /** An ended Tournament never moves again: no actor, no Emergency and no resource loss reaches it. */
    @Test
    void anEndedTournamentNeverMovesAgain() throws Exception {
        World w = world();
        UUID id = waitingPlayerHosted(w);
        cancellation.cancelByCreator(w.creator().id(), id);
        int history = Db.history(id).size();

        assertUnchanged(id, "CANCELLED", () -> cancellation.cancelByCreator(w.creator().id(), id),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
        assertUnchanged(id, "CANCELLED", () -> cancellation.cancelByVenue(w.account().id(), id, null),
                ApiErrorCode.OPERATIONAL_STATE_CHANGED);
        venueClosure(w, id);
        ResourceLoss loss = runner.run(new TestCommand<ResourceLoss>(LockSet.builder().tournaments(id)
                .resources(w.rooms().getFirst()).build(), c -> cascades.loseResource(c, id, w.rooms().getFirst(),
                TournamentResourceRemovalCause.RESOURCE_EMERGENCY_OUTAGE)));
        assertThat(loss).isEqualTo(ResourceLoss.NOT_AFFECTED);

        assertThat(Db.tournament(id).terminalReason()).isEqualTo("CREATOR_CANCELLED");
        assertThat(Db.history(id)).hasSize(history);
    }

    /**
     * FR-AVL-15: no timer decides before its deadline - the approval window, the checkpoint (so no
     * MINIMUM_PARTICIPANTS_NOT_REACHED before it, FR-TRN-12), the start and the end.
     */
    @Test
    void noTimerDecidesBeforeItsDeadline() {
        UUID pending = pending(world());
        UUID waiting = waitingVenueHosted(world());
        UUID confirmed = confirmed(world());
        UUID active = active(world());

        assertThat(due.fire(Tournaments.APPROVAL_EXPIRY + ":" + pending)).isFalse();
        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + waiting)).isFalse();
        assertThat(due.fire(Tournaments.START + ":" + confirmed)).isFalse();
        assertThat(due.fire(Tournaments.COMPLETION + ":" + active)).isFalse();

        assertThat(Db.tournament(pending).status()).isEqualTo("PENDING_VENUE_APPROVAL");
        assertThat(Db.tournament(waiting).status()).isEqualTo("WAITING_FOR_PLAYERS");
        assertThat(Db.tournament(confirmed).status()).isEqualTo("CONFIRMED");
        assertThat(Db.tournament(active).status()).isEqualTo("ACTIVE");
    }

    /** FRS section 2.2 "ACTIVE - resource loss with >= 1 operational assigned Resource remaining - ACTIVE". */
    @Test
    void anActiveTournamentWithARoomLeftGoesOn() throws Exception {
        World w = world();
        UUID id = active(w);

        outage(w, w.rooms().getFirst(), TrustStates.dbNow().plus(Duration.ofHours(1)));

        assertThat(Db.tournament(id).status()).isEqualTo("ACTIVE");
        assertThat(Db.tournament(id).terminalReason()).isNull();
        assertThat(Db.history(id).getLast().to()).isEqualTo("ACTIVE");
    }

}
