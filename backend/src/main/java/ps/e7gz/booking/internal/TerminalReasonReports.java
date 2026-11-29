package ps.e7gz.booking.internal;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.validation.ReportPeriod;

/**
 * The terminal-reason distribution (FR-AUD-11; PRD §4.2 G3; arch 11 §5.2; E7-104 D1-D3): the terminal bookings -
 * COMPLETED, NO_SHOW, REJECTED, CANCELLED, online and manual - whose stored {@code business_date} is in the period,
 * counted by outcome and reason. A scheduled reporting query over existing data (arch 01 §14 A5): one SELECT, no
 * storage. The causes and shares are derived from the counts ({@link Report}).
 */
@Component
public class TerminalReasonReports {

    static final String COUNTS = """
            SELECT b.status, b.terminal_reason, COUNT(*) AS n
              FROM booking.booking b
             WHERE b.status IN ('COMPLETED', 'NO_SHOW', 'REJECTED', 'CANCELLED')
               AND b.business_date BETWEEN :from AND :to
               AND (CAST(:venueId AS uuid) IS NULL OR b.venue_id = :venueId)
             GROUP BY b.status, b.terminal_reason
            """;

    /** The counts of one period; {@code venueId} null for every venue. */
    public record Report(ReportPeriod period, UUID venueId, long completed, long noShow, long unreasoned,
                         Map<BookingTerminalReason, Long> byReason) {

        public Report {
            Objects.requireNonNull(period, "period");
            EnumMap<BookingTerminalReason, Long> all = new EnumMap<>(BookingTerminalReason.class);
            for (BookingTerminalReason reason : BookingTerminalReason.values()) {
                all.put(reason, byReason.getOrDefault(reason, 0L));
            }
            byReason = Collections.unmodifiableMap(all);
        }

        /** REJECTED and CANCELLED bookings with their reason. */
        public long reasoned() {
            return byReason.values().stream().mapToLong(Long::longValue).sum();
        }

        /** Every terminal booking: the denominator of every share (PRD §4.2 "÷ all terminal bookings"). */
        public long terminal() {
            return completed + noShow + reasoned() + unreasoned;
        }

        public long count(TerminalReasonCause cause) {
            return byReason.entrySet().stream()
                    .filter(e -> TerminalReasonGroup.of(e.getKey()).cause() == cause)
                    .mapToLong(Map.Entry::getValue).sum();
        }

        /** The four operational and platform buckets (PRD §4.2). */
        public long operationallyCaused() {
            long sum = 0;
            for (TerminalReasonCause cause : TerminalReasonCause.values()) {
                if (cause.operationallyCaused()) {
                    sum += count(cause);
                }
            }
            return sum;
        }
    }

    private final CommandRunner runner;

    TerminalReasonReports(CommandRunner runner) {
        this.runner = runner;
    }

    /** For the Platform Admin: one read-only command on the admin connection, the Admin bound (D8). */
    public Report report(UUID adminId, ReportPeriod period, UUID venueId) {
        Objects.requireNonNull(adminId, "adminId");
        return runner.run(new Read<>(CommandScope.admin(adminId, CorrelationId.require(), LockSet.empty()),
                context -> compute(context, period, venueId)));
    }

    /** For the metrics job (D9): every venue, on the app connection. */
    Report everyVenue(ReportPeriod period) {
        return runner.run(new Read<>(CommandScope.shared(LockSet.empty()), context -> compute(context, period, null)));
    }

    Report compute(CommandContext context, ReportPeriod period, UUID venueId) {
        long[] completed = {0};
        long[] noShow = {0};
        long[] unreasoned = {0};
        Map<BookingTerminalReason, Long> byReason = new EnumMap<>(BookingTerminalReason.class);
        context.jdbc().sql(COUNTS)
                .param("from", period.from()).param("to", period.to()).param("venueId", venueId)
                .query((rs, row) -> {
                    String status = rs.getString("status");
                    String reason = rs.getString("terminal_reason");
                    long n = rs.getLong("n");
                    switch (status) {
                        case "COMPLETED" -> completed[0] += n;
                        case "NO_SHOW" -> noShow[0] += n;
                        default -> {
                            if (reason == null) {
                                unreasoned[0] += n;
                            } else {
                                byReason.merge(BookingTerminalReason.valueOf(reason), n, Long::sum);
                            }
                        }
                    }
                    return null;
                })
                .list();
        return new Report(period, venueId, completed[0], noShow[0], unreasoned[0], byReason);
    }

    /** A read-only command: SELECT only, no locks. */
    private record Read<R>(CommandScope scope, Function<CommandContext, R> body)
            implements Command<R> {

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.A_NEW_ACTIVITY_MARKETPLACE;           // no Venue in scope (ADR-022)
        }

        @Override
        public R execute(CommandContext context) {
            return body.apply(context);
        }
    }
}
