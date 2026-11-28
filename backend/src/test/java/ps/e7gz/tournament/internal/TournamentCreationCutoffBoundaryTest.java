package ps.e7gz.tournament.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.PlayMode;
import ps.e7gz.common.codes.TournamentHostType;
import ps.e7gz.common.codes.TournamentVisibility;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.DatabaseErrorCodes;
import ps.e7gz.common.money.Money;
import ps.e7gz.support.boundary.Boundary;
import ps.e7gz.support.boundary.TestCommands;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.Db;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;

/**
 * E7-90 (S6-P2) - the roadmap's Phase 6 exit criterion (arch 14 section 7): creation at {@code startAt - 1h59m} is
 * refused, at exactly {@code startAt - 2h} it succeeds - for both host types (FR-TRN-03, Product section 36.3:
 * {@code requestTime <= startAt - 2h}).
 *
 * <p>The rule is the database's ({@code tournament.prepare_tournament_insert}, {@code gd_tournament_creation_cutoff},
 * answered as {@code TOURNAMENT_CREATION_CUTOFF_PASSED}), and the request time is the command instant the database
 * samples after the locks ({@code tournament.command_now()}, arch 04 section 2.1). A request's {@code startAt} is fixed
 * before its command begins, so the exact second is reached the one way it can be: the Tournament is created inside a
 * test command whose {@code startAt} is that command's own instant plus two hours, give or take the
 * {@link Boundary} second (E7-45 pack). Note the cutoff is <b>inclusive</b> - exactly {@code -2h} is allowed - unlike
 * the FR-AVL-15 deadlines, where "at" already belongs to the deadline.
 *
 * <p>The {@code -1h59m} case and a request comfortably before the cutoff go through the real services.
 */
class TournamentCreationCutoffBoundaryTest extends TournamentScenarioTest {

    @Autowired
    Tournaments tournaments;

    static List<Arguments> sides() {
        List<Arguments> sides = new ArrayList<>();
        for (TournamentHostType host : TournamentHostType.values()) {
            for (Boundary side : Boundary.values()) {
                sides.add(Arguments.of(host, side));
            }
        }
        return sides;
    }

    /**
     * {@code createdAt} one second before, exactly at and one second after {@code startAt - 2h}: the first two create
     * the Tournament with its holds, the third is refused and holds nothing.
     */
    @ParameterizedTest(name = "{0}: created {1} startAt - 2h")
    @MethodSource("sides")
    void theCutoffIsTwoHoursBeforeTheStartToTheSecond(TournamentHostType host, Boundary side) {
        World w = world(Duration.ofMinutes(125));
        UUID id = UUID.randomUUID();
        NewTournament.Host by = host == TournamentHostType.PLAYER
                ? new NewTournament.Host.Player(w.creator().id(), false)
                : new NewTournament.Host.Venue(w.account().id());
        NewTournament locks = request(id, w, by, w.startAt());

        Throwable refused = catchThrowable(() -> runner.run(TestCommands.under(CommandScope.shared(locks.lockSet()),
                c -> {
                    // the cutoff (startAt - 2h) is the deadline; "now" is the command instant, on `side` of it
                    Instant startAt = side.deadline(c.commandNow()).plus(Duration.ofHours(2));
                    return tournaments.create(c, request(id, w, by, startAt));
                })));

        boolean permitted = side != Boundary.ONE_SECOND_AFTER;              // requestTime <= startAt - 2h
        if (permitted) {
            assertThat(refused).as("created %s the cutoff", side).isNull();
            Db.TournamentRow row = Db.tournament(id);
            assertThat(row.status()).isEqualTo(host == TournamentHostType.PLAYER ? "PENDING_VENUE_APPROVAL"
                    : "WAITING_FOR_PLAYERS");
            assertThat(Duration.between(row.createdAt(), startAt(id)))
                    .isEqualTo(Duration.ofHours(2).minus(side.offset()));
            assertThat(Db.activeHoldsOn(w.rooms())).isEqualTo(2);
        } else {
            assertThat(DatabaseErrorCodes.translate(refused)).contains(ApiErrorCode.TOURNAMENT_CREATION_CUTOFF_PASSED);
            assertThat(Db.exists(id)).isFalse();
            assertThat(Db.activeHoldsOn(w.rooms())).isZero();
        }
    }

    /** The roadmap's case through the real services: a start 1h59m from now is refused for both host types. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("hosts")
    void aStartOneHourFiftyNineMinutesAwayIsRefused(TournamentHostType host) {
        World w = world(Duration.ofMinutes(120));
        World inside = new World(w.venue(), w.account(), w.rooms(), w.creator(), w.sessionId(), w.businessDate(),
                w.startAt().minus(Duration.ofMinutes(1)));                  // 1h59m from now at most

        Throwable refused = catchThrowable(() -> create(host, inside));

        assertThat(DatabaseErrorCodes.translate(refused)).contains(ApiErrorCode.TOURNAMENT_CREATION_CUTOFF_PASSED);
        assertThat(Db.activeHoldsOn(w.rooms())).isZero();
    }

    /** And a start comfortably past the cutoff is created, through the same services. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("hosts")
    void aStartJustPastTheCutoffIsCreated(TournamentHostType host) {
        World w = world(Duration.ofMinutes(122));                       // at least 2h01m from now

        UUID id = create(host, w);

        assertThat(Db.exists(id)).isTrue();
        assertThat(Db.activeHoldsOn(w.rooms())).isEqualTo(2);
    }

    static TournamentHostType[] hosts() {
        return TournamentHostType.values();
    }

    private UUID create(TournamentHostType host, World w) {
        return host == TournamentHostType.PLAYER ? pending(w) : waitingVenueHosted(w);
    }

    private static NewTournament request(UUID id, World w, NewTournament.Host host, Instant startAt) {
        return new NewTournament(id, w.venue().id(), host, Activity.PLAYSTATION, PlayMode.SINGLE, 16, startAt, 120,
                TournamentVisibility.PUBLIC, null, Money.of("0.00"), Money.of("0.00"), w.sessionId(),
                w.businessDate(), w.rooms());
    }
}
