package ps.e7gz.tournament.internal;

import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.postgresql.Driver;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.PlayMode;
import ps.e7gz.common.codes.TournamentResourceRemovalCause;
import ps.e7gz.common.codes.TournamentVisibility;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.tournament.api.TournamentCascades;
import ps.e7gz.support.PostgresTestContainer;
import ps.e7gz.support.boundary.DueJobs;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;

/**
 * TEST-ONLY: Tournaments for other modules' tests (E7-93) - a fresh Venue's open Tournament and a Customer's Join,
 * through the real commands, and the participant row as stored.
 */
public final class TournamentFlows {

    private static final JdbcClient OWNER = JdbcClient.create(new SimpleDriverDataSource(new Driver(),
            PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR));

    private final TournamentCreation creation;
    private final TournamentParticipation participation;
    private final TournamentApproval approval;
    private final TournamentCancellation cancellation;
    private final DueJobs due;
    private final CommandRunner runner;
    private final TournamentCascades cascades;

    private TournamentFlows(ApplicationContext context) {
        this.creation = context.getBean(TournamentCreation.class);
        this.participation = context.getBean(TournamentParticipation.class);
        this.approval = context.getBean(TournamentApproval.class);
        this.cancellation = context.getBean(TournamentCancellation.class);
        TournamentBoundaries boundaries = context.getBean(TournamentBoundaries.class);
        this.due = DueJobs.of(context, new TournamentCheckpointHandler(boundaries),
                new TournamentStartHandler(boundaries));
        this.runner = context.getBean(CommandRunner.class);
        this.cascades = context.getBean(TournamentCascades.class);
    }

    /** E7-89: one Tournament and who runs it; {@code creatorId} is {@code null} for a Venue-hosted one. */
    public record Hosted(UUID tournamentId, UUID venueId, UUID venueAccountId, UUID creatorId, List<UUID> rooms) {
    }

    /** E7-89: a Player-hosted request, PENDING_VENUE_APPROVAL, its Creator not playing, starting {@code lead} from now. */
    public Hosted playerRequest(Duration lead) {
        World world = World.create(lead);
        UUID id = creation.requestByPlayer(world.creator().id(), world.venue().id(), false,
                TournamentRequest.of(Activity.PLAYSTATION, PlayMode.SINGLE, world.rooms(), 16, world.startAt(), 120,
                        TournamentVisibility.PUBLIC, null, null)).id();
        return new Hosted(id, world.venue().id(), world.account().id(), world.creator().id(), world.rooms());
    }

    /** E7-89: a Venue-hosted Tournament, WAITING_FOR_PLAYERS, starting {@code lead} from now (16 places). */
    public Hosted venueHosted(Duration lead) {
        World world = World.create(lead);
        UUID id = creation.createByVenue(world.account().id(), TournamentRequest.of(Activity.PLAYSTATION,
                PlayMode.SINGLE, world.rooms(), 16, world.startAt(), 120, TournamentVisibility.PUBLIC, null,
                null)).id();
        return new Hosted(id, world.venue().id(), world.account().id(), null, world.rooms());
    }

    public void approve(Hosted request) {
        approval.approve(request.venueAccountId(), request.tournamentId());
    }

    public void reject(Hosted request) {
        approval.reject(request.venueAccountId(), request.tournamentId());
    }

    /** The Venue's cancel without the Owner PIN: a WAITING_FOR_PLAYERS Tournament. */
    public void cancelByVenue(Hosted tournament) {
        cancellation.cancelByVenue(tournament.venueAccountId(), tournament.tournamentId(), null);
    }

    public void leave(UUID customerId, UUID tournamentId) {
        participation.leave(customerId, tournamentId);
    }

    public void remove(UUID organizerId, UUID tournamentId, UUID participantUserId) {
        participation.remove(organizerId, tournamentId, participantUserId);
    }

    /** Moves the Tournament one minute past its checkpoint and fires T8 (confirm or cancel). */
    public void checkpoint(UUID tournamentId) {
        TournamentParticipantsIntegrationTest.Shift.pastCheckpoint(tournamentId, Duration.ofMinutes(1));
        if (!due.fire(Tournaments.CHECKPOINT + ":" + tournamentId)) {
            throw new IllegalStateException("No checkpoint job fired for Tournament " + tournamentId);
        }
    }

    /** The Tournament as if made {@code by} earlier: its instants, timers and holds move back together. */
    public static void shiftBack(UUID tournamentId, Duration by) {
        TournamentParticipantsIntegrationTest.Shift.back(tournamentId, by);
    }

    /** Moves the Tournament 30 seconds past its start and fires T9 (its checkpoint first): ACTIVE with 8+ players. */
    public void start(UUID tournamentId) {
        TournamentParticipantsIntegrationTest.Shift.pastStart(tournamentId, Duration.ofSeconds(30));
        if (!due.fire(Tournaments.START + ":" + tournamentId)) {
            throw new IllegalStateException("No start job fired for Tournament " + tournamentId);
        }
    }

    /** {@code room} enters Owner Review (as E7-84's cascade writes it) and the Tournament loses it (E7-94). */
    public void loseRoomToOwnerReview(UUID tournamentId, UUID room) {
        LockSet locks = LockSet.builder().tournaments(tournamentId).resources(room).build();
        runner.run(new TournamentsIntegrationTest.TestCommand<>(locks, c -> {
            TournamentResourceLossIntegrationTest.enterOwnerReview(c, room);
            return cascades.loseResource(c, tournamentId, room,
                    TournamentResourceRemovalCause.RESOURCE_OWNER_REVIEW_REQUIRED);
        }));
    }

    /** The account as FR-ACC-10's anonymisation leaves it ({@code ck_user_anonymised_pii}), past its guards. */
    public static void anonymise(UUID userId) {
        TournamentParticipantsIntegrationTest.Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        UPDATE iam.user_account
                           SET full_name = '', email = '', password_hash = '',
                               phone_e164 = 'anonymised:' || id::text, anonymised_at = now()
                         WHERE id = :id""")
                .param("id", userId).update());
    }

    /** {@code n} fresh verified Customers join; returns them in join order. */
    public List<UUID> joinNew(UUID tournamentId, int n) {
        List<UUID> players = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID player = ps.e7gz.support.fixtures.Fixtures.aUser().verified().create().id();
            participation.join(player, tournamentId);
            players.add(player);
        }
        return players;
    }

    public static TournamentFlows of(ApplicationContext context) {
        return new TournamentFlows(context);
    }

    /** A Venue-hosted Tournament at a fresh Venue, WAITING_FOR_PLAYERS, starting two days from now (16 places). */
    public UUID openTournament() {
        World world = World.create();
        return creation.createByVenue(world.account().id(), TournamentRequest.of(Activity.PLAYSTATION,
                PlayMode.SINGLE, world.rooms(), 16, world.startAt(), 120, TournamentVisibility.PUBLIC, null,
                null)).id();
    }

    /** As {@link #openTournament()}, starting {@code lead} from now. */
    public UUID openTournament(Duration lead) {
        World world = World.create(lead);
        return creation.createByVenue(world.account().id(), TournamentRequest.of(Activity.PLAYSTATION,
                PlayMode.SINGLE, world.rooms(), 16, world.startAt(), 120, TournamentVisibility.PUBLIC, null,
                null)).id();
    }

    public void join(UUID customerId, UUID tournamentId) {
        participation.join(customerId, tournamentId);
    }

    /** A private Tournament's invite code. */
    public static String inviteCode(UUID tournamentId) {
        return OWNER.sql("SELECT invite_code FROM tournament.tournament WHERE id = :id").param("id", tournamentId)
                .query(String.class).single();
    }

    /** {@code STATUS:CAUSE} of the Customer's row, the cause empty unless INELIGIBLE. */
    public static String participant(UUID tournamentId, UUID userId) {
        return OWNER.sql("""
                        SELECT status || ':' || COALESCE(ineligible_reason, '') FROM tournament.tournament_participant
                         WHERE tournament_id = :t AND user_id = :u""")
                .param("t", tournamentId).param("u", userId).query(String.class).single();
    }
}
