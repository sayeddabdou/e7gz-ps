package ps.e7gz.booking.api;

import java.time.LocalDate;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.money.Money;

/**
 * The Venue's revenue (FR-VEN-36, FR-AUD-08, arch 09 section 4.1), built once for the Overview (FR-VEN-35, E7-115) and
 * the Revenue page (E7-104). Only COMPLETED bookings count, online and manual, with their venue price (PO decision 6
 * Oct 2026), and COMPLETED tournaments with their stored venue cost (FR-TRN-30, FR-AUD-09; E7-104 D11, through
 * {@link TournamentRevenue}); CONFIRMED, ACTIVE and every cancelled, rejected or no-show one count nothing. Aggregated
 * on the stored {@code business_date} (arch 04 section 4.3), never on a calendar date of {@code start_at}. No payment
 * method, cash/card split or reconciliation figure (FR-VEN-36).
 */
public interface VenueRevenue {

    /**
     * Everything the Venue earned on the business dates {@code [from, to]}, both inclusive - online, manual and
     * tournament together; {@link Money#ZERO} when there is none. Reads on the command's transaction.
     */
    default Money completed(CommandContext command, UUID venueId, LocalDate from, LocalDate to) {
        return breakdown(command, venueId, from, to).total().total();
    }

    /** The same revenue by source and by activity. Reads on the command's transaction. */
    Breakdown breakdown(CommandContext command, UUID venueId, LocalDate from, LocalDate to);

    /** Online and manual: the venue price ({@code venue_price_total}, never the Booking Fee); tournament: venue cost. */
    record Figures(Money online, Money manual, Money tournament) {

        public static final Figures NONE = new Figures(Money.ZERO, Money.ZERO, Money.ZERO);

        public Figures {
            Objects.requireNonNull(online, "online");
            Objects.requireNonNull(manual, "manual");
            Objects.requireNonNull(tournament, "tournament");
        }

        public Money total() {
            return online.plus(manual).plus(tournament);
        }

        public Figures plus(Figures other) {
            return new Figures(online.plus(other.online), manual.plus(other.manual),
                    tournament.plus(other.tournament));
        }
    }

    /** {@code byActivity} holds only the activities with revenue, in the enum order. */
    record Breakdown(Figures total, Map<Activity, Figures> byActivity) {

        public Breakdown {
            Objects.requireNonNull(total, "total");
            EnumMap<Activity, Figures> ordered = new EnumMap<>(Activity.class);
            ordered.putAll(byActivity);
            byActivity = Collections.unmodifiableMap(ordered);
        }
    }
}
