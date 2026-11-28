package ps.e7gz.tournament.api;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.money.Money;

/**
 * A Venue's tournament revenue, for the Booking module's {@code VenueRevenue} (FR-VEN-36, FR-AUD-08/09, FR-TRN-30;
 * E7-104 D11).
 */
public interface TournamentRevenue {

    /**
     * The stored venue cost ({@code venue_cost_total}) of the Venue's COMPLETED tournaments whose business date is in
     * {@code [from, to]}, both inclusive, by activity; an activity with none is absent. Cancelled and rejected
     * tournaments contribute nothing (FR-TRN-30). Reads on the command's transaction.
     */
    Map<Activity, Money> completed(CommandContext command, UUID venueId, LocalDate from, LocalDate to);
}
