package ps.e7gz.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.notification.api.NotifiedTournaments.NotifiedTournament;
import ps.e7gz.notification.internal.VenueTournamentApprovalExpiringHandler.Decision;

/**
 * E7-89 (Spec v5 section 52.5 "Tournament Approval Request Expiring"): the Venue is warned 3 minutes before its approval
 * deadline, only while the request is still pending and the deadline still ahead.
 */
class VenueTournamentApprovalExpiringHandlerTest {

    private static final Instant DEADLINE = Instant.parse("2026-12-01T10:10:00Z");

    @Test
    void itWarnsInTheLastThreeMinutesOfAPendingRequest() {
        assertThat(VenueTournamentApprovalExpiringHandler.LEAD).isEqualTo(Duration.ofMinutes(3));
        assertThat(decide(TournamentStatus.PENDING_VENUE_APPROVAL, DEADLINE.minusSeconds(180)))
                .isEqualTo(Decision.SEND);
        assertThat(decide(TournamentStatus.PENDING_VENUE_APPROVAL, DEADLINE.minusMillis(1)))
                .isEqualTo(Decision.SEND);
    }

    @Test
    void anEarlyWakeIsNotYet() {
        assertThat(decide(TournamentStatus.PENDING_VENUE_APPROVAL, DEADLINE.minusSeconds(181)))
                .isEqualTo(Decision.NOT_YET);
    }

    /** Review Focus 4: answered, cancelled or expired before the reminder fires - no warning after the fact. */
    @Test
    void supersededOnceAnswered() {
        for (TournamentStatus status : List.of(TournamentStatus.WAITING_FOR_PLAYERS, TournamentStatus.REJECTED,
                TournamentStatus.CANCELLED)) {
            assertThat(decide(status, DEADLINE.minusSeconds(60))).as(status.name()).isEqualTo(Decision.SUPERSEDED);
        }
        assertThat(decide(TournamentStatus.PENDING_VENUE_APPROVAL, DEADLINE)).as("the deadline has come")
                .isEqualTo(Decision.SUPERSEDED);
        assertThat(VenueTournamentApprovalExpiringHandler.decide(Optional.empty(), DEADLINE.minusSeconds(60)))
                .as("no such Tournament").isEqualTo(Decision.SUPERSEDED);
    }

    private static Decision decide(TournamentStatus status, Instant now) {
        NotifiedTournament tournament = new NotifiedTournament(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                true, status, DEADLINE, List.of());
        return VenueTournamentApprovalExpiringHandler.decide(Optional.of(tournament), now);
    }
}
