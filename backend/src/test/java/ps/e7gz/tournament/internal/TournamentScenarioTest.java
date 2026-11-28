package ps.e7gz.tournament.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.aDefaultPrice;
import static ps.e7gz.support.fixtures.Fixtures.aResource;
import static ps.e7gz.support.fixtures.Fixtures.aUser;
import static ps.e7gz.support.fixtures.Fixtures.aVenue;
import static ps.e7gz.support.fixtures.Fixtures.aVenueAccount;
import static ps.e7gz.support.fixtures.Fixtures.anOperatingSession;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.postgresql.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import ps.e7gz.audit.AuditFixtures;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.codes.ConsoleType;
import ps.e7gz.common.codes.PlayMode;
import ps.e7gz.common.codes.TournamentResourceRemovalCause;
import ps.e7gz.common.codes.TournamentVisibility;
import ps.e7gz.common.codes.VenueAccountStatus;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.identity.api.AccountDeletionTournaments;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;
import ps.e7gz.support.boundary.DueJobs;
import ps.e7gz.support.boundary.TestCommands;
import ps.e7gz.support.fixtures.Fixtures;
import ps.e7gz.support.fixtures.TrustStates;
import ps.e7gz.tournament.api.TournamentCascades;
import ps.e7gz.tournament.api.TournamentCascades.ResourceLoss;
import ps.e7gz.tournament.internal.TournamentApprovalIntegrationTest.Backdate;
import ps.e7gz.tournament.internal.TournamentParticipantsIntegrationTest.Shift;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.Db;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.TestCommand;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;
import ps.e7gz.trust.api.TournamentParticipantCauses;
import ps.e7gz.venue.internal.VenueAccounts;

/**
 * TEST-ONLY base of the E7-90 (S6-P2) proofs: a fresh Venue per Tournament, the Tournament brought to each live state
 * through the real commands and deadline worker, and every cause applied through its real producer - the Venue's HTTP
 * routes, the Platform Admin's, the deadline worker - or, where noted, the port the producer calls. Raw SQL only plants
 * a cause's history past its triggers (as the engine's own tests do) or moves a Tournament's instants back
 * ({@link Shift}, {@link Backdate}).
 */
@AutoConfigureMockMvc
abstract class TournamentScenarioTest extends IntegrationTest {

    static final JdbcClient OWNER = JdbcClient.create(new SimpleDriverDataSource(new Driver(),
            PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR));
    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    private static final Duration LEAD = Duration.ofMinutes(125);
    static final String OWNER_PIN = TournamentParticipantsIntegrationTest.OWNER_PIN;

    @Autowired
    ApplicationContext context;

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens accessTokens;

    @Autowired
    CommandRunner runner;

    @Autowired
    TournamentCreation creation;

    @Autowired
    TournamentApproval approval;

    @Autowired
    TournamentParticipation participation;

    @Autowired
    TournamentCancellation cancellation;

    @Autowired
    TournamentBoundaries boundaries;

    @Autowired
    TournamentCascades cascades;

    @Autowired
    TournamentParticipantCauses banCauses;

    @Autowired
    AccountDeletionTournaments deletions;

    @Autowired
    VenueAccounts venueAccounts;

    @Autowired
    PasswordEncoder encoder;

    DueJobs due;
    private CorrelationId.Scope correlation;
    UUID admin;

    @BeforeEach
    void open() {
        correlation = CorrelationId.open(CorrelationId.generate());
        due = DueJobs.of(context, new TournamentApprovalExpiryHandler(approval),
                new TournamentCheckpointHandler(boundaries), new TournamentStartHandler(boundaries),
                new TournamentCompletionHandler(boundaries));
        admin = AuditFixtures.admin();
    }

    @AfterEach
    void close() {
        correlation.close();
    }

    // ------------------------------------------------------------------------------------------------ states

    /**
     * A Venue with an enabled account, two PS5 rooms at EGP 100.00 an hour, a Verified Player whose VERIFIED status is
     * one historical transition (so it can be revoked), and one Operating Session from an hour ago to four hours past a
     * start {@link #LEAD} from now - so an Emergency declared now falls inside it, before and after a {@link Shift}.
     */
    World world() {
        return world(LEAD);
    }

    /** As {@link #world()}, the start {@code lead} from now (to the minute, rounded down). */
    World world(Duration lead) {
        Fixtures.User creator = aUser().verified().create();
        TrustStates.projection(creator.id(), 0, 1, 10, "VERIFIED");
        plantVerified(creator.id());
        return worldFor(creator, lead);
    }

    /** As {@link #world()}, for a Creator who already has one. */
    World worldFor(Fixtures.User creator) {
        return worldFor(creator, LEAD);
    }

    private World worldFor(Fixtures.User creator, Duration lead) {
        Fixtures.Venue venue = aVenue().active().offering(Activity.PLAYSTATION).create();
        Fixtures.VenueAccount account = aVenueAccount().forVenue(venue).create();
        List<UUID> rooms = List.of(
                aResource().at(venue).playStation(ConsoleType.PS5).create().id(),
                aResource().at(venue).playStation(ConsoleType.PS5).create().id());
        aDefaultPrice().forVenue(venue).playStation(ConsoleType.PS5, PlayMode.SINGLE).hourly("100.00").create();
        Instant now = TrustStates.dbNow();
        Instant startAt = now.plus(lead).truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime from = LocalDateTime.ofInstant(now.minus(Duration.ofHours(1)), CAIRO)
                .truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime to = LocalDateTime.ofInstant(startAt.plus(Duration.ofHours(4)), CAIRO);
        LocalDate day = from.toLocalDate();
        UUID session = anOperatingSession().forVenue(venue).on(day.toString(), from.toString(), to.toString())
                .create().id();
        return new World(venue, account, rooms, creator, session, day, startAt);
    }

    static TournamentRequest shape(World w) {
        return TournamentRequest.of(Activity.PLAYSTATION, PlayMode.SINGLE, w.rooms(), 16, w.startAt(), 120,
                TournamentVisibility.PUBLIC, null, null);
    }

    /** The World's Creator asks, not playing: PENDING_VENUE_APPROVAL. */
    UUID pending(World w) {
        return creation.requestByPlayer(w.creator().id(), w.venue().id(), false, shape(w)).id();
    }

    /** As {@link #pending}, and the Venue approves: WAITING_FOR_PLAYERS. */
    UUID waitingPlayerHosted(World w) {
        UUID id = pending(w);
        approval.approve(w.account().id(), id);
        return id;
    }

    /** The Venue's own: WAITING_FOR_PLAYERS. */
    UUID waitingVenueHosted(World w) {
        return creation.createByVenue(w.account().id(), shape(w)).id();
    }

    /** Venue-hosted, 8 players, through its real checkpoint: CONFIRMED, starting in about 59 minutes. */
    UUID confirmed(World w) {
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastCheckpoint(id, Duration.ofMinutes(1));
        assertThat(due.fire(Tournaments.CHECKPOINT + ":" + id)).isTrue();
        assertThat(Db.tournament(id).status()).isEqualTo("CONFIRMED");
        return id;
    }

    /** Venue-hosted, 8 players, through its real checkpoint and start: ACTIVE since 30 s ago. */
    UUID active(World w) {
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Shift.pastStart(id, Duration.ofSeconds(30));
        assertThat(due.fire(Tournaments.START + ":" + id)).isTrue();            // checkpoint, then start
        assertThat(Db.tournament(id).status()).isEqualTo("ACTIVE");
        return id;
    }

    List<UUID> joinN(UUID tournamentId, int n) {
        List<UUID> players = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID player = aUser().verified().create().id();
            participation.join(player, tournamentId);
            players.add(player);
        }
        return players;
    }

    // ------------------------------------------------------------------------------------------------ causes

    /** The Platform Admin disables the Venue Account (O10, E7-78). */
    void disable(World w) {
        venueAccounts.setStatus(admin, w.account().id(), VenueAccountStatus.DISABLED, "Support ticket 90");
    }

    /** The Platform Admin revokes the Verified Player status over the real route (O15). */
    void revoke(UUID userId) throws Exception {
        mvc.perform(post("/api/v1/admin/verified-players/" + userId + "/revoke")
                        .header("Authorization", "Bearer " + accessTokens.issue(AuthSubjectType.ADMIN, admin))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Fraud review\"}"))
                .andExpect(status().isOk());
    }

    /** The Venue declares an Emergency Closure now, expected to end an hour after the Tournament starts. */
    void venueClosure(World w, UUID tournamentId) throws Exception {
        declare(w, "/venue-closure", "{\"reason\":\"Power cut\",\"expectedEndAt\":\""
                + startAt(tournamentId).plus(Duration.ofHours(1)) + "\"}");
    }

    /** The Venue declares a Resource Emergency Outage on {@code room} now, expected back at {@code back}. */
    String outage(World w, UUID room, Instant back) throws Exception {
        return declare(w, "/resource-outage", "{\"resourceId\":\"" + room
                + "\",\"reason\":\"Overheating\",\"expectedReturnAt\":\"" + back + "\"}");
    }

    /**
     * An Owner Review through its real producer (E7-84, FR-OPS-28): a short outage on {@code room} that ends before the
     * Tournament starts, a maintenance history over the rolling limit, and the Venue ends the outage - the room enters
     * OWNER_REVIEW_REQUIRED and its cascade reaches every live Tournament on it.
     */
    void ownerReviewAtTheEndOfAnOutage(World w, UUID room) throws Exception {
        String emergency = outage(w, room, TrustStates.dbNow().plus(Duration.ofMinutes(30)));
        overThreshold(room);
        mvc.perform(post("/api/v1/venue/emergencies/" + emergency + "/end")
                        .header("Authorization", "Bearer " + accessTokens.issue(AuthSubjectType.VENUE,
                                w.account().id()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
    }

    /**
     * An Owner Review on a room of an ACTIVE Tournament, handed over the way E7-84's cascade hands it over
     * ({@link TournamentCascades#loseResource}): a real outage on a room in use would remove it as an outage first.
     */
    ResourceLoss ownerReviewHandedOver(UUID tournamentId, UUID room) {
        return runner.run(new TestCommand<>(LockSet.builder().tournaments(tournamentId).resources(room).build(), c -> {
            TournamentResourceLossIntegrationTest.enterOwnerReview(c, room);
            return cascades.loseResource(c, tournamentId, room,
                    TournamentResourceRemovalCause.RESOURCE_OWNER_REVIEW_REQUIRED);
        }));
    }

    void reconcileBans(UUID userId) {
        runner.run(new TestCommand<>(LockSet.builder().users(userId).build(), c -> {
            banCauses.reconcileBans(c, userId);
            return null;
        }));
    }

    /** The anonymisation and its Tournament side, in one Admin command naming the User (O19). */
    void delete(UUID userId) {
        runner.run(TestCommands.under(CommandScope.admin(admin, CorrelationId.require(),
                LockSet.builder().users(userId).build()), c -> {
                    c.jdbc().sql("SELECT iam.anonymise_user(:u, 'Deletion request')").param("u", userId)
                            .query(UUID.class).single();
                    deletions.accountDeleted(c, userId);
                    return null;
                }));
    }

    void ownerPin(World w) {
        OWNER.sql("""
                        INSERT INTO iam.venue_owner_secret (venue_account_id, owner_password_hash, changed_at, version)
                        VALUES (:account, :hash, now() - interval '1 day', 0)
                        ON CONFLICT (venue_account_id) DO NOTHING""")
                .param("account", w.account().id()).param("hash", encoder.encode(OWNER_PIN)).update();
    }

    String declare(World w, String path, String body) throws Exception {
        String response = mvc.perform(post("/api/v1/venue/emergencies" + path)
                        .header("Authorization", "Bearer " + accessTokens.issue(AuthSubjectType.VENUE,
                                w.account().id()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(response).path("data").path("id").asText();
    }

    /** A maintenance history over the rolling limit on {@code room}, past the triggers (as E7-84's own test). */
    static void overThreshold(UUID room) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO operations.maintenance_window (id, resource_id, period, reason, owner_password_used)
                        VALUES (gen_random_uuid(), :room, tstzrange(clock_timestamp() - interval '30 hours',
                                clock_timestamp() - interval '4 hours', '[)'), 'Repeated faults', true)""")
                .param("room", room).update());
    }

    /** One VERIFIED transition a day ago, past the triggers: the status the Creator earned (E7-72). */
    static void plantVerified(UUID userId) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        INSERT INTO trust.verified_player_transition (id, user_id, transition_id, from_status, to_status,
                                                                      occurred_at, cause)
                        VALUES (gen_random_uuid(), :user, gen_random_uuid(), 'NOT_VERIFIED', 'VERIFIED',
                                clock_timestamp() - interval '1 day', 'TRUST_QUALIFICATION')""")
                .param("user", userId).update());
    }

    /** Ends the Ban at {@code at} as its history: the instant and its duration, triggers off. */
    static void endBan(UUID banId, Instant at) {
        OffsetDateTime utc = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        Shift.withoutTriggers(jdbc -> jdbc.sql("""
                        UPDATE trust.ban_instance
                           SET ends_at = :at,
                               duration = make_interval(secs => EXTRACT(EPOCH FROM CAST(:at AS timestamptz))
                                                                - EXTRACT(EPOCH FROM activated_at))
                         WHERE id = :id""")
                .param("at", utc).param("id", banId).update());
    }

    Instant startAt(UUID tournamentId) {
        return OWNER.sql("SELECT start_at FROM tournament.tournament WHERE id = :id").param("id", tournamentId)
                .query(OffsetDateTime.class).single().toInstant();
    }

    /** {@code STATUS:CAUSE} of the row, the cause empty unless INELIGIBLE; {@code null} when there is no row. */
    static String participantRow(UUID tournamentId, UUID userId) {
        return OWNER.sql("""
                        SELECT status || ':' || COALESCE(ineligible_reason, '') FROM tournament.tournament_participant
                         WHERE tournament_id = :t AND user_id = :u""")
                .param("t", tournamentId).param("u", userId).query(String.class).optional().orElse(null);
    }

    /** The call is refused with {@code code}, and the Tournament is still {@code status} with no new history row. */
    static void assertUnchanged(UUID tournamentId, String status, Runnable call, ApiErrorCode code) {
        int history = Db.history(tournamentId).size();
        Throwable refused = catchThrowable(call::run);
        assertThat(refused).isInstanceOf(ApiException.class);
        assertThat(((ApiException) refused).code()).isEqualTo(code);
        assertThat(Db.tournament(tournamentId).status()).isEqualTo(status);
        assertThat(Db.history(tournamentId)).hasSize(history);
    }
}
