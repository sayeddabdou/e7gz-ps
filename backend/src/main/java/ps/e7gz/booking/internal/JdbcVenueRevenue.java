package ps.e7gz.booking.internal;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ps.e7gz.booking.api.VenueRevenue;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.money.Money;
import ps.e7gz.tournament.api.TournamentRevenue;

/**
 * {@link VenueRevenue} over {@code booking.booking} (one SUM per activity and source) and {@link TournamentRevenue},
 * both on the command's transaction.
 */
@Component
class JdbcVenueRevenue implements VenueRevenue {

    /** Every source of {@code booking.booking} counts (ONLINE and MANUAL); only the status decides. */
    static final String COMPLETED_REVENUE = """
            SELECT b.activity, b.source, SUM(b.venue_price_total) AS amount
              FROM booking.booking b
             WHERE b.venue_id = :venueId AND b.status = 'COMPLETED'
               AND b.business_date BETWEEN :from AND :to
             GROUP BY b.activity, b.source
            """;

    private final TournamentRevenue tournaments;

    JdbcVenueRevenue(TournamentRevenue tournaments) {
        this.tournaments = tournaments;
    }

    @Override
    public Breakdown breakdown(CommandContext command, UUID venueId, LocalDate from, LocalDate to) {
        Objects.requireNonNull(venueId, "venueId");
        if (to.isBefore(Objects.requireNonNull(from, "from"))) {
            throw new IllegalArgumentException("to must not be before from: " + from + " > " + to);
        }
        Map<Activity, Figures> byActivity = new EnumMap<>(Activity.class);
        command.jdbc().sql(COMPLETED_REVENUE)
                .param("venueId", venueId).param("from", from).param("to", to)
                .query((rs, row) -> {
                    Money amount = Money.of(rs.getBigDecimal("amount"));
                    Figures figures = "ONLINE".equals(rs.getString("source"))
                            ? new Figures(amount, Money.ZERO, Money.ZERO)
                            : new Figures(Money.ZERO, amount, Money.ZERO);
                    return byActivity.merge(Activity.valueOf(rs.getString("activity")), figures, Figures::plus);
                })
                .list();
        tournaments.completed(command, venueId, from, to).forEach((activity, amount) ->
                byActivity.merge(activity, new Figures(Money.ZERO, Money.ZERO, amount), Figures::plus));
        Figures total = byActivity.values().stream().reduce(Figures.NONE, Figures::plus);
        return new Breakdown(total, byActivity);
    }
}
