package ps.e7gz.booking.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import ps.e7gz.common.codes.BookingTerminalReason;

/**
 * The FR-AUD-11 business metrics (NFR-27, arch 11 §5.2 G3; E7-104 D9): gauges that show the last report the metrics
 * job published, NaN until its first run. The numbers stay derivable from the database, so a metrics outage never
 * loses them; the exact figures are the admin report's ({@code GET /admin/reports/terminal-reasons}). A gauge is a
 * double by nature, so the rate here is for dashboards only.
 */
public class TerminalReasonMetrics {

    static final String PREFIX = "e7gz.report.terminal";

    private final AtomicReference<TerminalReasonReports.Report> last = new AtomicReference<>();

    public TerminalReasonMetrics(MeterRegistry registry) {
        gauge(registry, PREFIX + ".bookings", "Terminal bookings in the window", r -> r.terminal());
        gauge(registry, PREFIX + ".unreasoned", "Terminal bookings without a reason - target zero",
                r -> r.unreasoned());
        gauge(registry, PREFIX + ".operational_rate", "Operational and platform causes ÷ terminal bookings, percent",
                r -> r.terminal() == 0 ? Double.NaN : 100.0 * r.operationallyCaused() / r.terminal());
        for (TerminalReasonCause cause : TerminalReasonCause.values()) {
            Gauge.builder(PREFIX + ".by_cause", this, m -> m.value(r -> r.count(cause)))
                    .description("Terminal bookings of this FR-AUD-11 cause").tag("cause", cause.name())
                    .register(registry);
        }
        for (BookingTerminalReason reason : BookingTerminalReason.values()) {
            Gauge.builder(PREFIX + ".by_reason", this, m -> m.value(r -> r.byReason().get(reason)))
                    .description("Terminal bookings with this reason").tag("reason", reason.name())
                    .register(registry);
        }
    }

    public void publish(TerminalReasonReports.Report report) {
        last.set(report);
    }

    private void gauge(MeterRegistry registry, String name, String description,
                       ToDoubleFunction<TerminalReasonReports.Report> value) {
        Gauge.builder(name, this, m -> m.value(value)).description(description).register(registry);
    }

    private double value(ToDoubleFunction<TerminalReasonReports.Report> value) {
        TerminalReasonReports.Report report = last.get();
        return report == null ? Double.NaN : value.applyAsDouble(report);
    }
}
