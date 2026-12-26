package ps.e7gz.booking.internal;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.observability.LatestReport;
import ps.e7gz.common.observability.ReportGauges;
import ps.e7gz.common.observability.ReportGauges.Ratio;

/**
 * The FR-AUD-11 business metrics (NFR-27, arch 11 §5.2 G3; E7-104 D9): gauges that show the last report the metrics
 * job published, NaN until its first run and when
 * they are no longer current ({@link LatestReport}). The numbers stay derivable from the database, so a metrics outage
 * never
 * loses them; the exact figures are the admin report's ({@code GET /admin/reports/terminal-reasons}).
 */
public class TerminalReasonMetrics {

    static final String PREFIX = "e7gz.report.terminal";

    private final LatestReport<TerminalReasonReports.Report> last;

    public TerminalReasonMetrics(MeterRegistry registry, Duration refreshEvery) {
        last = new LatestReport<>(refreshEvery);
        ReportGauges.count(registry, PREFIX + ".bookings", "Terminal bookings in the window", Tags.empty(),
                of(TerminalReasonReports.Report::terminal));
        ReportGauges.count(registry, PREFIX + ".unreasoned", "Terminal bookings without a reason - target zero",
                Tags.empty(), of(TerminalReasonReports.Report::unreasoned));
        ReportGauges.percent(registry, PREFIX + ".operational_rate",
                "Operational and platform causes ÷ terminal bookings, percent", Tags.empty(),
                of(r -> new Ratio(r.operationallyCaused(), r.terminal())));
        for (TerminalReasonCause cause : TerminalReasonCause.values()) {
            ReportGauges.count(registry, PREFIX + ".by_cause", "Terminal bookings of this FR-AUD-11 cause",
                    Tags.of("cause", cause.name()), of(r -> r.count(cause)));
        }
        for (BookingTerminalReason reason : BookingTerminalReason.values()) {
            ReportGauges.count(registry, PREFIX + ".by_reason", "Terminal bookings with this reason",
                    Tags.of("reason", reason.name()), of(r -> r.byReason().get(reason)));
        }
    }

    public void publish(TerminalReasonReports.Report report) {
        last.publish(report);
    }

    /** The value of the last report, null before the first. */
    private <T> Supplier<T> of(Function<TerminalReasonReports.Report, T> value) {
        return () -> {
            TerminalReasonReports.Report report = last.get();
            return report == null ? null : value.apply(report);
        };
    }
}
