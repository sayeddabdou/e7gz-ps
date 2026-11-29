package ps.e7gz.tournament.internal;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.money.Money;
import ps.e7gz.tournament.api.TournamentRevenue;

/**
 * {@link TournamentRevenue} over {@code tournament.tournament}: the stored venue cost becomes revenue on its
 * {@code business_date} from the COMPLETED state alone, nothing recomputed (FR-TRN-30, FR-AUD-09; see
 * {@code Tournaments#complete}). One SUM per activity on the command's transaction.
 */
@Component
class JdbcTournamentRevenue implements TournamentRevenue {

    static final String COMPLETED_REVENUE = """
            SELECT t.activity, SUM(t.venue_cost_total) AS amount
              FROM tournament.tournament t
             WHERE t.venue_id = :venueId AND t.status = 'COMPLETED'
               AND t.business_date BETWEEN :from AND :to
             GROUP BY t.activity
            """;

    @Override
    public Map<Activity, Money> completed(CommandContext command, UUID venueId, LocalDate from, LocalDate to) {
        Objects.requireNonNull(venueId, "venueId");
        Map<Activity, Money> byActivity = new EnumMap<>(Activity.class);
        command.jdbc().sql(COMPLETED_REVENUE)
                .param("venueId", venueId).param("from", from).param("to", to)
                .query((rs, row) -> byActivity.put(Activity.valueOf(rs.getString("activity")),
                        Money.of(rs.getBigDecimal("amount"))))
                .list();
        return byActivity;
    }
}
