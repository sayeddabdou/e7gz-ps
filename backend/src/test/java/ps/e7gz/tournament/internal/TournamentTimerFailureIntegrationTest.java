package ps.e7gz.tournament.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ps.e7gz.support.boundary.DueJobs;
import ps.e7gz.tournament.internal.TournamentParticipantsIntegrationTest.Shift;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.Db;
import ps.e7gz.tournament.internal.TournamentsIntegrationTest.World;

/**
 * E7-90 (PO decision F5, 28 Nov 2026): a Tournament timer whose attempt fails is recorded like any other job - the
 * attempt counted, the error kept - although its due time is its boundary, which the database keeps immutable
 * ({@code tournament.guard_tournament_scheduled_job}) and the live Tournament requires PENDING or LEASED. Before, the
 * worker's back-off moved {@code due_at} and was refused, so the failure was never recorded: no attempt counted, no
 * error kept, never FAILED. Now it stays PENDING at its own due time, is backed off by the worker, is never FAILED,
 * and still runs once the cause is gone - after its attempts are used up too.
 *
 * <p>The failure is an integrity fault planted past the triggers - an assigned room DISABLED, which FR-VEN-14 never
 * lets happen while it is held - so the checkpoint's confirmation is refused every time
 * ({@code tournament.assert_resources_operational}).
 */
class TournamentTimerFailureIntegrationTest extends TournamentScenarioTest {

    @Test
    void aFailingTournamentTimerIsRecordedAtItsOwnDueTimeAndRunsOnceTheFaultIsGone() {
        World w = world();
        UUID id = waitingVenueHosted(w);
        joinN(id, 8);
        Instant checkpoint = Shift.pastCheckpoint(id, Duration.ofMinutes(1));
        String key = Tournaments.CHECKPOINT + ":" + id;
        baseState(w.rooms().getFirst(), "DISABLED");

        for (int attempt = 1; attempt <= 7; attempt++) {                    // past the 5 allowed attempts
            assertThat(due.fire(key)).as("attempt %d recorded", attempt).isTrue();

            DueJobs.JobRow job = DueJobs.job(key);
            assertThat(job.status()).as("never FAILED while the Tournament is live").isEqualTo("PENDING");
            assertThat(job.attempt()).isEqualTo(attempt);
            assertThat(job.dueAt()).as("its boundary, unchanged").isEqualTo(checkpoint);
            assertThat(lastError(key)).contains("not operationally eligible");
            assertThat(Db.tournament(id).status()).isEqualTo("WAITING_FOR_PLAYERS");
        }

        baseState(w.rooms().getFirst(), "ACTIVE");
        assertThat(due.fire(key)).isTrue();

        assertThat(Db.tournament(id).status()).isEqualTo("CONFIRMED");
        assertThat(DueJobs.job(key).status()).isEqualTo("DONE");
    }

    private static void baseState(UUID room, String state) {
        Shift.withoutTriggers(jdbc -> jdbc.sql("UPDATE resource.resource SET base_state = :state WHERE id = :id")
                .param("state", state).param("id", room).update());
    }

    private static String lastError(String key) {
        return OWNER.sql("SELECT last_error FROM technical.scheduled_job WHERE idempotency_key = :key")
                .param("key", key).query(String.class).single();
    }
}
