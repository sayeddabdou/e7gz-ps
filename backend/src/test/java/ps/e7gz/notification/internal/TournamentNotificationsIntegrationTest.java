package ps.e7gz.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.messaging.internal.OutboxDrain;
import ps.e7gz.notification.api.NotifiedTournaments;
import ps.e7gz.scheduling.api.ScheduledJobs;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.boundary.DueJobs;
import ps.e7gz.tournament.internal.TournamentFlows;
import ps.e7gz.tournament.internal.TournamentFlows.Hosted;

/**
 * E7-89 (Spec v5 sections 52.2 and 52.5; PO decisions 27 Nov 2026): the tournament events, through the real commands and
 * the real outbox, create each notification exactly once for the right recipients - every consumer runs twice, as a
 * redelivered event does (Review Focus 1) - and the Venue's approval-expiring reminder fires once.
 */
class TournamentNotificationsIntegrationTest extends IntegrationTest {

    @Autowired
    DataSource appDataSource;

    @Autowired
    ApplicationContext context;

    @Autowired
    ObjectMapper json;

    @Autowired
    CommandRunner runner;

    @Autowired
    NotificationService notifications;

    @Autowired
    ScheduledJobs jobs;

    @Autowired
    NotifiedTournaments tournaments;

    JdbcClient db;
    TournamentFlows flows;
    TournamentNotificationConsumer consumer;
    CorrelationId.Scope correlation;

    @BeforeEach
    void setUp() {
        db = JdbcClient.create(appDataSource);
        flows = TournamentFlows.of(context);
        consumer = new TournamentNotificationConsumer(runner, notifications, jobs, tournaments);
        correlation = CorrelationId.open(CorrelationId.generate());
    }

    @AfterEach
    void tearDown() {
        correlation.close();
    }

    @Test
    void aRequestTellsTheVenueOnceAndItsReminderFiresOnceNearTheDeadline() {
        Hosted request = flows.playerRequest(Duration.ofHours(3));
        drain();

        assertThat(count(request.venueId(), request.tournamentId(), "VENUE_NEW_TOURNAMENT_REQUEST")).isOne();
        String key = VenueTournamentApprovalExpiringHandler.TYPE + ":" + request.tournamentId();
        assertThat(DueJobs.job(key).status()).isEqualTo("PENDING");

        TournamentFlows.shiftBack(request.tournamentId(), Duration.ofMinutes(8));     // the deadline 2 minutes away
        DueJobs due = DueJobs.of(context, new VenueTournamentApprovalExpiringHandler(tournaments, notifications));
        assertThat(due.fire(key)).isTrue();

        assertThat(count(request.venueId(), request.tournamentId(), "VENUE_TOURNAMENT_APPROVAL_EXPIRING")).isOne();
    }

    @Test
    void approvalAndRejectionTellTheCreatorOnce() {
        Hosted approved = flows.playerRequest(Duration.ofHours(3));
        Hosted rejected = flows.playerRequest(Duration.ofHours(3));
        flows.approve(approved);
        flows.reject(rejected);
        drain();

        assertThat(count(approved.creatorId(), approved.tournamentId(), "TOURNAMENT_REQUEST_APPROVED")).isOne();
        assertThat(count(rejected.creatorId(), rejected.tournamentId(), "TOURNAMENT_REQUEST_REJECTED")).isOne();
        assertThat(count(rejected.venueId(), rejected.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();
    }

    @Test
    void aJoinTellsTheJoinerOnce() {
        Hosted tournament = flows.venueHosted(Duration.ofHours(3));
        UUID player = flows.joinNew(tournament.tournamentId(), 1).getFirst();
        drain();

        assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_JOINED")).isOne();
    }

    @Test
    void theCheckpointConfirmationTellsEveryPlayerAndTheVenueMinimumReached() {
        Hosted tournament = flows.venueHosted(Duration.ofMinutes(125));
        List<UUID> players = flows.joinNew(tournament.tournamentId(), 8);
        flows.checkpoint(tournament.tournamentId());
        drain();

        for (UUID player : players) {
            assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_MINIMUM_REACHED")).isOne();
        }
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_MINIMUM_REACHED")).isOne();
        assertThat(variant(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_MINIMUM_REACHED"))
                .isEqualTo("VENUE");
    }

    @Test
    void theMinimumNotReachedTellsPlayersCheckpointCancelledAndTheVenueCancelled() {
        Hosted tournament = flows.venueHosted(Duration.ofMinutes(125));
        List<UUID> players = flows.joinNew(tournament.tournamentId(), 7);
        flows.checkpoint(tournament.tournamentId());
        drain();

        for (UUID player : players) {
            assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_CHECKPOINT_CANCELLED")).isOne();
        }
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
    }

    /** Review Focus 5, and the Venue's own cancel tells the Venue nothing. */
    @Test
    void leftAndRemovedPlayersAreNotTold() {
        Hosted tournament = flows.playerRequest(Duration.ofHours(3));
        flows.approve(tournament);
        List<UUID> players = flows.joinNew(tournament.tournamentId(), 3);
        flows.leave(players.get(0), tournament.tournamentId());
        flows.remove(tournament.creatorId(), tournament.tournamentId(), players.get(1));
        flows.cancelByVenue(tournament);
        drain();

        assertThat(count(tournament.creatorId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
        assertThat(count(players.get(2), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
        assertThat(count(players.get(0), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();
        assertThat(count(players.get(1), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();
    }

    /**
     * Final review m1: a Creator whose account was deleted (anonymised, FR-ACC-10) is not told, as a participant
     * INELIGIBLE / ACCOUNT_DELETED is not; the players still are.
     */
    @Test
    void aDeletedCreatorIsNotTold() {
        Hosted tournament = flows.playerRequest(Duration.ofHours(3));
        flows.approve(tournament);
        UUID player = flows.joinNew(tournament.tournamentId(), 1).getFirst();
        drain();
        TournamentFlows.anonymise(tournament.creatorId());
        flows.cancelByVenue(tournament);
        drain();

        assertThat(count(tournament.creatorId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();
        assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
    }

    /**
     * Spec v5 sections 37.12 and 52.2 (E7-94's cascade, end to end): an ACTIVE Tournament losing one of its two rooms
     * tells every player Resource Availability Changed and the Venue nothing; losing the last one tells the players No
     * Operational Resources, the Venue Tournament Cancelled, and raises one Auto Cancelled admin alert.
     */
    @Test
    void aLostRoomTellsThePlayersAndTheLastOneCancelsWithNoOperationalResources() {
        Hosted tournament = flows.venueHosted(Duration.ofMinutes(125));
        List<UUID> players = flows.joinNew(tournament.tournamentId(), 8);
        flows.start(tournament.tournamentId());
        drain();

        flows.loseRoomToOwnerReview(tournament.tournamentId(), tournament.rooms().get(0));
        drain();
        for (UUID player : players) {
            assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED")).isOne();
        }
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isZero();

        flows.loseRoomToOwnerReview(tournament.tournamentId(), tournament.rooms().get(1));
        drain();
        for (UUID player : players) {
            assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES"))
                    .isOne();
        }
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
        assertThat(db.sql("""
                        SELECT count(*) FROM admin.admin_alert
                         WHERE kind = 'TOURNAMENT_AUTO_CANCELLED' AND subject_id = :t""")
                .param("t", tournament.tournamentId()).query(Long.class).single()).isOne();
    }

    /** An operational cascade before the start (Spec v5 section 37.12): a plain cancellation for players and Venue. */
    @Test
    void aRoomLostBeforeTheStartCancelsForThePlayersAndTheVenue() {
        Hosted tournament = flows.venueHosted(Duration.ofHours(3));
        List<UUID> players = flows.joinNew(tournament.tournamentId(), 2);
        flows.loseRoomToOwnerReview(tournament.tournamentId(), tournament.rooms().get(0));
        drain();

        for (UUID player : players) {
            assertThat(count(player, tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
        }
        assertThat(count(tournament.venueId(), tournament.tournamentId(), "TOURNAMENT_CANCELLED")).isOne();
        assertThat(count(players.get(0), tournament.tournamentId(), "TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES"))
                .isZero();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    void drain() {
        OutboxDrain.drain(appDataSource, json, OperationalCancellationNotificationsIntegrationTest.twice(consumer));
    }

    long count(UUID recipient, UUID tournamentId, String code) {
        return db.sql("""
                        SELECT count(*) FROM notification.notification
                         WHERE recipient_id = :r AND tournament_id = :t AND code = :code""")
                .param("r", recipient).param("t", tournamentId).param("code", code).query(Long.class).single();
    }

    String variant(UUID recipient, UUID tournamentId, String code) {
        return db.sql("""
                        SELECT params->>'variant' FROM notification.notification
                         WHERE recipient_id = :r AND tournament_id = :t AND code = :code""")
                .param("r", recipient).param("t", tournamentId).param("code", code).query(String.class).single();
    }
}
