package ps.e7gz.inventory.sweep.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.aUser;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.inventory.sweep.api.InvariantCheck;
import ps.e7gz.inventory.sweep.api.InvariantViolation;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-100: the two Sev-1 conditions of arch 11 section 5.4 the nightly sweep did not look for yet. The database refuses
 * both states, so each is planted by the migration owner with the guards off, in one transaction that is rolled back.
 */
class TrustAndTournamentCheckTest extends IntegrationTest {

    @Autowired
    List<InvariantCheck> checks;

    @Test
    void theSweepRunsBoth() {
        assertThat(checks).extracting(InvariantCheck::invariant)
                .contains(TrustReplayCheck.INVARIANT, TournamentParticipantCheck.INVARIANT);
    }

    /** NFR-05: a projection that is the replay of its events is quiet; one counter changed behind it is named. */
    @Test
    void aProjectionThatIsNotItsReplayIsFound() {
        UUID user = aUser().verified().create().id();
        inRolledBackTransaction(db -> {
            db.sql("DELETE FROM trust.trust_projection WHERE user_id = :user").param("user", user).update();
            db.sql("""
                            INSERT INTO trust.trust_projection (user_id, last_effective_at, last_event_sequence,
                                    consecutive_no_shows, penalty_stage, current_threshold, completed_attended_count,
                                    vp_qualification, vp_operational_status, recomputed_at)
                            SELECT :user, r.last_effective_at, r.last_event_sequence, r.consecutive_no_shows,
                                   r.penalty_stage, r.current_threshold, r.completed_attended_count,
                                   r.vp_qualification, 'NOT_VERIFIED', now()
                              FROM trust.replay_state(:user) r""").param("user", user).update();
            assertThat(found(new TrustReplayCheck(), db, user)).isEmpty();

            db.sql("UPDATE trust.trust_projection SET consecutive_no_shows = 1 WHERE user_id = :user")
                    .param("user", user).update();
            assertThat(found(new TrustReplayCheck(), db, user)).containsExactly(
                    Map.of("fields", "consecutive_no_shows"));
        });
    }

    /** ADR-023: {@code INELIGIBLE/BAN} keeps a place only while the account exists. */
    @Test
    void aDeletedAccountStillHoldingAPlaceIsFound() {
        inRolledBackTransaction(db -> {
            UUID tournament = tournament("WAITING_FOR_PLAYERS");
            UUID user = aUser().verified().create().id();
            participant(db, tournament, user, "INELIGIBLE", "BAN");
            assertThat(found(new TournamentParticipantCheck(), db, tournament)).isEmpty();

            db.sql("ALTER TABLE iam.user_account DROP CONSTRAINT ck_user_anonymised_pii").update();  // rolled back
            db.sql("UPDATE iam.user_account SET anonymised_at = now() WHERE id = :user").param("user", user).update();
            assertThat(found(new TournamentParticipantCheck(), db, tournament)).containsExactly(
                    Map.of("defect", "DELETED_ACCOUNT_HOLDS_PLACE", "count", "1"));
        });
    }

    @Test
    void aCauseWithoutIneligibleAndIneligibleWithoutACauseAreFound() {
        inRolledBackTransaction(db -> {
            UUID tournament = tournament("WAITING_FOR_PLAYERS");
            db.sql("ALTER TABLE tournament.tournament_participant "
                    + "DROP CONSTRAINT ck_tournament_participant_cause_shape").update();     // rolled back with the rest
            participant(db, tournament, UUID.randomUUID(), "JOINED", "BAN");
            participant(db, tournament, UUID.randomUUID(), "INELIGIBLE", null);
            participant(db, tournament, UUID.randomUUID(), "JOINED", null);

            assertThat(found(new TournamentParticipantCheck(), db, tournament)).containsExactly(
                    Map.of("defect", "INVALID_CAUSE_SHAPE", "count", "2"));
        });
    }

    /** FR-TRN-13: 8 places; a banned player keeps one, a player who left does not. */
    @Test
    void morePlacesThanTheCapacityAreFound() {
        inRolledBackTransaction(db -> {
            UUID tournament = tournament("WAITING_FOR_PLAYERS");
            for (int i = 0; i < 7; i++) {
                participant(db, tournament, UUID.randomUUID(), "JOINED", null);
            }
            participant(db, tournament, UUID.randomUUID(), "INELIGIBLE", "BAN");
            participant(db, tournament, UUID.randomUUID(), "LEFT", null);
            assertThat(found(new TournamentParticipantCheck(), db, tournament)).isEmpty();

            participant(db, tournament, UUID.randomUUID(), "JOINED", null);
            assertThat(found(new TournamentParticipantCheck(), db, tournament)).containsExactly(
                    Map.of("defect", "OVER_CAPACITY", "count", "9"));
        });
    }

    private static List<Map<String, String>> found(InvariantCheck check, JdbcClient db, UUID subject) {
        return check.detect(db).stream().filter(v -> v.subjectId().equals(subject)).map(InvariantViolation::facts)
                .toList();
    }

    private static UUID tournament(String status) {
        return ReportSeed.tournament(ReportSeed.venue("Sweep " + UUID.randomUUID()), Activity.PLAYSTATION, status,
                "100.00", "2062-05-10");
    }

    private static void participant(JdbcClient db, UUID tournament, UUID user, String status, String cause) {
        db.sql("""
                        INSERT INTO tournament.tournament_participant (id, tournament_id, user_id, status, joined_at,
                                                                       status_changed_at, ineligible_reason)
                        VALUES (gen_random_uuid(), :tournament, :user, :status, :at, :at, :cause)""")
                .param("tournament", tournament).param("user", user).param("status", status).param("cause", cause)
                .param("at", OffsetDateTime.parse("2062-05-09T12:00:00Z")).update();
    }

    private static void inRolledBackTransaction(Consumer<JdbcClient> body) {
        SingleConnectionDataSource owner = new SingleConnectionDataSource(PostgresTestContainer.jdbcUrl(DATABASE),
                MIGRATOR, MIGRATOR, true);
        owner.setAutoCommit(false);
        try {
            JdbcClient db = JdbcClient.create(owner);
            db.sql("SET LOCAL session_replication_role = replica").update();
            try {
                body.accept(db);
            } finally {
                db.sql("ROLLBACK").update();
            }
        } finally {
            owner.destroy();
        }
    }
}
