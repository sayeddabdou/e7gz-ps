package ps.e7gz.attendance.internal;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.validation.ReportPeriod;

/**
 * The attendance mix and the check-in capture rate per venue (FR-AUD-12; PRD §4.2 G4; arch 11 §5.2 R3; E7-104 D4-D7).
 * The population is the ONLINE bookings whose stored {@code business_date} is in the period: a Manual Booking has no
 * attendance actions (FR-MAN-04) and is always NOT_APPLICABLE (FR-MAN-06). The mix is the current
 * {@code attendance_record.result} (an Admin correction included), NULL or no record being "unresolved". The capture
 * rate is ATTENDED ÷ bookings that reached ACTIVE - those with a status transition to ACTIVE in their history, so one
 * later cancelled or terminated still counts. One SELECT, no storage (arch 01 §14 A5).
 */
@Component
public class AttendanceReports {

    static final String COUNTS = """
            SELECT b.venue_id, v.name AS venue_name, ar.result,
                   EXISTS (SELECT 1 FROM booking.booking_history h
                            WHERE h.booking_id = b.id AND h.entry_kind = 'STATUS_TRANSITION'
                              AND h.to_status = 'ACTIVE') AS reached_active,
                   COUNT(*) AS n
              FROM booking.booking b
              JOIN venue.venue v ON v.id = b.venue_id
              LEFT JOIN attendance.attendance_record ar ON ar.booking_id = b.id
             WHERE b.source = 'ONLINE'
               AND b.business_date BETWEEN :from AND :to
               AND (CAST(:venueId AS uuid) IS NULL OR b.venue_id = :venueId)
             GROUP BY 1, 2, 3, 4
            """;

    /** The counts of one population; every result present, zero or not. */
    public record Figures(Map<AttendanceResult, Long> results, long unresolved, long reachedActive,
                          long attendedOfReachedActive) {

        public Figures {
            EnumMap<AttendanceResult, Long> all = new EnumMap<>(AttendanceResult.class);
            for (AttendanceResult result : AttendanceResult.values()) {
                all.put(result, results.getOrDefault(result, 0L));
            }
            results = Collections.unmodifiableMap(all);
        }

        public long resolved() {
            return results.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    public record VenueFigures(UUID venueId, String venueName, Figures figures) {
    }

    /** {@code venues} ordered by name, then id. */
    public record Report(ReportPeriod period, UUID venueId, Figures overall, List<VenueFigures> venues) {

        public Report {
            Objects.requireNonNull(period, "period");
            venues = List.copyOf(venues);
        }
    }

    private final CommandRunner runner;

    AttendanceReports(CommandRunner runner) {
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
        Tally overall = new Tally(null, null);
        Map<UUID, Tally> byVenue = new LinkedHashMap<>();
        context.jdbc().sql(COUNTS)
                .param("from", period.from()).param("to", period.to()).param("venueId", venueId)
                .query((rs, row) -> {
                    UUID venue = rs.getObject("venue_id", UUID.class);
                    String name = rs.getString("venue_name");
                    String result = rs.getString("result");
                    boolean reached = rs.getBoolean("reached_active");
                    long n = rs.getLong("n");
                    AttendanceResult parsed = result == null ? null : AttendanceResult.valueOf(result);
                    overall.add(parsed, reached, n);
                    byVenue.computeIfAbsent(venue, id -> new Tally(id, name)).add(parsed, reached, n);
                    return null;
                })
                .list();
        List<VenueFigures> venues = byVenue.values().stream()
                .sorted((x, y) -> {
                    int byName = x.name.compareTo(y.name);
                    return byName != 0 ? byName : x.id.compareTo(y.id);
                })
                .map(t -> new VenueFigures(t.id, t.name, t.figures()))
                .toList();
        return new Report(period, venueId, overall.figures(), venues);
    }

    private static final class Tally {

        final UUID id;
        final String name;
        final Map<AttendanceResult, Long> results = new EnumMap<>(AttendanceResult.class);
        long unresolved;
        long reachedActive;
        long attendedOfReachedActive;

        Tally(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        void add(AttendanceResult result, boolean reached, long n) {
            if (result == null) {
                unresolved += n;
            } else {
                results.merge(result, n, Long::sum);
            }
            if (reached) {
                reachedActive += n;
                if (result == AttendanceResult.ATTENDED) {
                    attendedOfReachedActive += n;
                }
            }
        }

        Figures figures() {
            return new Figures(results, unresolved, reachedActive, attendedOfReachedActive);
        }
    }

    /** A read-only command: SELECT only, no locks. */
    private record Read<R>(CommandScope scope, Function<CommandContext, R> body) implements Command<R> {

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
