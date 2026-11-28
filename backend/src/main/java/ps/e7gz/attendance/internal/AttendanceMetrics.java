package ps.e7gz.attendance.internal;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.observability.ReportGauges;
import ps.e7gz.common.observability.ReportGauges.Ratio;

/**
 * The FR-AUD-12 business metrics (NFR-27, arch 11 §5.2 G4, the capture rate "surfaced per venue", R3; E7-104 D9):
 * gauges that show the last report the metrics job published, NaN until its first run. The per-venue rates are
 * replaced as a whole on each run, so a venue with no online booking in the window drops out. The exact figures are
 * the admin report's ({@code GET /admin/reports/attendance}).
 */
public class AttendanceMetrics {

    static final String PREFIX = "e7gz.report.attendance";

    private final AtomicReference<AttendanceReports.Report> last = new AtomicReference<>();
    private final ReportGauges.PercentRows venueCaptureRates;

    public AttendanceMetrics(MeterRegistry registry) {
        for (AttendanceResult result : AttendanceResult.values()) {
            ReportGauges.count(registry, PREFIX + ".results", "Online bookings with this attendance result",
                    Tags.of("result", result.name()), overall(f -> f.results().get(result)));
        }
        ReportGauges.count(registry, PREFIX + ".unresolved", "Online bookings with no attendance result yet",
                Tags.empty(), overall(AttendanceReports.Figures::unresolved));
        ReportGauges.percent(registry, PREFIX + ".capture_rate",
                "ATTENDED ÷ online bookings that reached ACTIVE, percent", Tags.empty(),
                overall(AttendanceMetrics::captureRate));
        venueCaptureRates = new ReportGauges.PercentRows(registry, PREFIX + ".capture_rate.venue",
                "ATTENDED ÷ online bookings that reached ACTIVE at one venue, percent");
    }

    public void publish(AttendanceReports.Report report) {
        last.set(report);
        Map<Tags, Ratio> rows = new LinkedHashMap<>();
        report.venues().forEach(v -> rows.put(Tags.of("venue_id", v.venueId().toString()), captureRate(v.figures())));
        venueCaptureRates.replace(rows);
    }

    /** The overall value of the last report, null before the first. */
    private <T> Supplier<T> overall(Function<AttendanceReports.Figures, T> value) {
        return () -> {
            AttendanceReports.Report report = last.get();
            return report == null ? null : value.apply(report.overall());
        };
    }

    private static Ratio captureRate(AttendanceReports.Figures figures) {
        return new Ratio(figures.attendedOfReachedActive(), figures.reachedActive());
    }
}
