package ps.e7gz.booking.internal;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import ps.e7gz.booking.api.VenueRevenue;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.validation.ReportPeriod;
import ps.e7gz.venue.api.VenueAccountVenues;

/**
 * The Revenue page of the Venue Dashboard (FR-VEN-36, FR-AUD-08; the E7-39 carry-forward in E7-104) for the signed-in
 * account's own venue: the shared {@link VenueRevenue} read of the Overview, over any business-date period, in one
 * read-only command.
 */
@Component
public class VenueRevenues {

    private final CommandRunner runner;
    private final VenueAccountVenues accounts;
    private final VenueRevenue revenue;

    VenueRevenues(CommandRunner runner, VenueAccountVenues accounts, VenueRevenue revenue) {
        this.runner = runner;
        this.accounts = accounts;
        this.revenue = revenue;
    }

    public VenueRevenue.Breakdown of(UUID venueAccountId, ReportPeriod period) {
        UUID venueId = accounts.venueOf(Objects.requireNonNull(venueAccountId, "venueAccountId"));
        return runner.run(new Read(context -> revenue.breakdown(context, venueId, period.from(), period.to())));
    }

    /** A read-only command: one READ COMMITTED transaction, no locks (as the Overview's). */
    private record Read(Function<CommandContext, VenueRevenue.Breakdown> body)
            implements Command<VenueRevenue.Breakdown> {

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.B_EXISTING_COMMITMENT_OPERATIONAL;
        }

        @Override
        public CommandScope scope() {
            return CommandScope.shared(LockSet.empty());
        }

        @Override
        public VenueRevenue.Breakdown execute(CommandContext context) {
            return body.apply(context);
        }
    }
}
