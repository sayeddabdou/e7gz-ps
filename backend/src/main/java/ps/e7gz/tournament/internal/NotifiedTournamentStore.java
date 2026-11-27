package ps.e7gz.tournament.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.TournamentHostType;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.notification.api.NotifiedTournaments;

/**
 * {@link NotifiedTournaments} for the tournament notifications (E7-89): the Tournament's row ({@link Tournaments#CURRENT})
 * and the participants to tell. Read-only.
 */
@Component
class NotifiedTournamentStore implements NotifiedTournaments {

    /** JOINED, and INELIGIBLE because of a Ban only (Spec v5 section 37.4: the slot stays held), in join order. */
    static final String PLAYERS = """
            SELECT p.user_id FROM tournament.tournament_participant p
             WHERE p.tournament_id = :id
               AND (p.status = 'JOINED' OR (p.status = 'INELIGIBLE' AND p.ineligible_reason = 'BAN'))
             ORDER BY p.joined_at, p.user_id
            """;

    private final Tournaments tournaments;

    NotifiedTournamentStore(Tournaments tournaments) {
        this.tournaments = tournaments;
    }

    @Override
    public Optional<NotifiedTournament> find(CommandContext command, UUID tournamentId) {
        return tournaments.current(command, tournamentId).map(t -> new NotifiedTournament(t.id(), t.venueId(),
                t.creatorUserId(), t.hostType() == TournamentHostType.PLAYER, t.status(), t.approvalExpiresAt(),
                players(command, t.id())));
    }

    private static List<UUID> players(CommandContext command, UUID tournamentId) {
        return command.jdbc().sql(PLAYERS).param("id", tournamentId).query(UUID.class).list();
    }
}
