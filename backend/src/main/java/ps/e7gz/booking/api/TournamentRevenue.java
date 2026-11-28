package ps.e7gz.booking.api;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.money.Money;

/**
 * Port: a Venue's tournament revenue, for {@link VenueRevenue} (FR-VEN-36, FR-AUD-08/09, FR-TRN-30; E7-104 D11).
 * Declared here and implemented by the Tournament module, which owns {@code tournament.tournament} and already
 * depends on this module's {@code api}, so Booking never depends on Tournament (CLAUDE.md §3, E7-56 pattern).
 */
public interface TournamentRevenue {

    /**
     * The stored venue cost ({@code venue_cost_total}) of the Venue's COMPLETED tournaments whose business date is in
     * {@code [from, to]}, both inclusive, by activity; an activity with none is absent. Cancelled and rejected
     * tournaments contribute nothing (FR-TRN-30). Reads on the command's transaction.
     */
    Map<Activity, Money> completed(CommandContext command, UUID venueId, LocalDate from, LocalDate to);
}
