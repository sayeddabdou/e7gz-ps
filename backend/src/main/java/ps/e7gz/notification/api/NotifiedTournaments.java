package ps.e7gz.notification.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.common.command.CommandContext;

/**
 * Read-only: what the tournament notifications need to know about one Tournament (E7-89; Spec v5 section 52). Implemented
 * by the tournament module: the interface lives here, not in {@code tournament.api}, because the tournament module
 * already uses the venue module, which uses this one, so a notification -> tournament dependency would be a cycle
 * ({@code ArchitectureTest}) - the same arrangement as {@link NotifiedBookings}. Runs on the caller's command
 * transaction.
 */
public interface NotifiedTournaments {

    /** The Tournament as it is now in the caller's transaction; empty when there is no such Tournament. */
    Optional<NotifiedTournament> find(CommandContext command, UUID tournamentId);

    /**
     * @param creatorUserId     the Player Creator; {@code null} for a Venue-hosted Tournament or a Creator whose account
     *                          was deleted (FR-ACC-10)
     * @param approvalExpiresAt the Venue's approval deadline; {@code null} for a Venue-hosted Tournament
     * @param players           the participants to tell, in join order: JOINED, and INELIGIBLE only because of a Ban
     *                          (their slot is held and they may come back, Spec v5 section 37.4); never LEFT, REMOVED or
     *                          INELIGIBLE / ACCOUNT_DELETED
     */
    record NotifiedTournament(UUID tournamentId, UUID venueId, UUID creatorUserId, boolean playerHosted,
                              TournamentStatus status, Instant approvalExpiresAt, List<UUID> players) {

        public NotifiedTournament {
            Objects.requireNonNull(tournamentId, "tournamentId");
            Objects.requireNonNull(venueId, "venueId");
            Objects.requireNonNull(status, "status");
            players = List.copyOf(players);
        }
    }
}
