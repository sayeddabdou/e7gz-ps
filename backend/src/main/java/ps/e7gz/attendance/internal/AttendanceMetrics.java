package ps.e7gz.attendance.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import ps.e7gz.common.codes.AttendanceResult;

/**
 * The FR-AUD-12 business metrics (NFR-27, arch 11 §5.2 G4, the capture rate "surfaced per venue", R3; E7-104 D9):
 * gauges that show the last report the metrics job published, NaN until its first run. The per-venue rates are
 * replaced as a whole on each run, so a venue with no online booking in the window drops out. The exact figures are
 * the admin report's ({@code GET /admin/reports/attendance}); a gauge is a double, for dashboards only.
 */
public class AttendanceMetrics {

    static final String PREFIX = "e7gz.report.attendance";

    private final AtomicReference<AttendanceReports.Report> last = new AtomicReference<>();
    private final MultiGauge venueCaptureRates;

    public AttendanceMetrics(MeterRegistry registry) {
        for (AttendanceResult result : AttendanceResult.values()) {
            Gauge.builder(PREFIX + ".results", this, m -> m.overall(f -> f.results().get(result)))
                    .description("Online bookings with this attendance result").tag("result", result.name())
                    .register(registry);
        }
        Gauge.builder(PREFIX + ".unresolved", this, m -> m.overall(AttendanceReports.Figures::unresolved))
                .description("Online bookings with no attendance result yet").register(registry);
        Gauge.builder(PREFIX + ".capture_rate", this, m -> m.overall(AttendanceMetrics::captureRate))
                .description("ATTENDED ÷ online bookings that reached ACTIVE, percent").register(registry);
        venueCaptureRates = MultiGauge.builder(PREFIX + ".capture_rate.venue")
                .description("ATTENDED ÷ online bookings that reached ACTIVE at one venue, percent")
                .register(registry);
    }

    public void publish(AttendanceReports.Report report) {
        last.set(report);
        venueCaptureRates.register(report.venues().stream()
                .map(v -> MultiGauge.Row.of(Tags.of("venue_id", v.venueId().toString()), captureRate(v.figures())))
                .toList(), true);
    }

    private double overall(ToDoubleFunction<AttendanceReports.Figures> value) {
        AttendanceReports.Report report = last.get();
        return report == null ? Double.NaN : value.applyAsDouble(report.overall());
    }

    private static double captureRate(AttendanceReports.Figures figures) {
        return figures.reachedActive() == 0 ? Double.NaN
                : 100.0 * figures.attendedOfReachedActive() / figures.reachedActive();
    }
}
