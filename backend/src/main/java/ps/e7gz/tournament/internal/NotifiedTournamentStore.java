package ps.e7gz.tournament.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.TournamentHostType;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.identity.api.CustomerContacts;
import ps.e7gz.notification.api.NotifiedTournaments;

/**
 * {@link NotifiedTournaments} for the tournament notifications (E7-89): the Tournament's row ({@link Tournaments#CURRENT})
 * and the participants to tell. Read-only. A Creator whose account was deleted (anonymised, FR-ACC-10) is not handed
 * over - as a participant INELIGIBLE / ACCOUNT_DELETED is not - so no one addresses an account that is gone.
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
    private final CustomerContacts customers;

    NotifiedTournamentStore(Tournaments tournaments, CustomerContacts customers) {
        this.tournaments = tournaments;
        this.customers = customers;
    }

    @Override
    public Optional<NotifiedTournament> find(CommandContext command, UUID tournamentId) {
        return tournaments.current(command, tournamentId).map(t -> new NotifiedTournament(t.id(), t.venueId(),
                liveCreator(command, t.creatorUserId()), t.hostType() == TournamentHostType.PLAYER, t.status(),
                t.approvalExpiresAt(), players(command, t.id())));
    }

    /** The Creator while the account exists; an anonymised account has no phone ({@link CustomerContacts.Contact}). */
    private UUID liveCreator(CommandContext command, UUID creatorUserId) {
        if (creatorUserId == null) {
            return null;
        }
        return customers.find(command, creatorUserId).filter(contact -> contact.phone() != null)
                .map(CustomerContacts.Contact::userId).orElse(null);
    }

    private static List<UUID> players(CommandContext command, UUID tournamentId) {
        return command.jdbc().sql(PLAYERS).param("id", tournamentId).query(UUID.class).list();
    }
}
