package ps.e7gz.attendance.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.validation.ReportPeriod;

/** E7-104 (D9): the FR-AUD-12 gauges, overall and per venue, carry the last published report. */
class AttendanceMetricsTest {

    private static final ReportPeriod MARCH = new ReportPeriod(LocalDate.parse("2048-03-01"),
            LocalDate.parse("2048-03-31"));

    @Test
    void theGaugesShowTheLastReportAndDropVenuesThatLeftIt() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AttendanceMetrics metrics = new AttendanceMetrics(registry, Duration.ofMinutes(15));
        UUID alpha = UUID.randomUUID();
        UUID beta = UUID.randomUUID();
        AttendanceReports.Figures a = new AttendanceReports.Figures(
                Map.of(AttendanceResult.ATTENDED, 2L, AttendanceResult.ABSENT_NO_SHOW, 1L), 1, 4, 2);
        AttendanceReports.Figures b = new AttendanceReports.Figures(Map.of(AttendanceResult.ATTENDED, 1L), 0, 1, 1);
        AttendanceReports.Figures all = new AttendanceReports.Figures(
                Map.of(AttendanceResult.ATTENDED, 3L, AttendanceResult.ABSENT_NO_SHOW, 1L), 1, 5, 3);

        assertThat(registry.get("e7gz.report.attendance.capture_rate").gauge().value()).isNaN();

        metrics.publish(new AttendanceReports.Report(MARCH, null, all, List.of(
                new AttendanceReports.VenueFigures(alpha, "Alpha", a),
                new AttendanceReports.VenueFigures(beta, "Beta", b))));

        assertThat(registry.get("e7gz.report.attendance.results").tag("result", "ATTENDED").gauge().value())
                .isEqualTo(3);
        assertThat(registry.get("e7gz.report.attendance.results").tag("result", "NOT_APPLICABLE").gauge().value())
                .isZero();
        assertThat(registry.get("e7gz.report.attendance.capture_rate").gauge().value()).isEqualTo(60.0);
        assertThat(registry.get("e7gz.report.attendance.capture_rate.venue").tag("venue_id", alpha.toString())
                .gauge().value()).isEqualTo(50.0);
        assertThat(registry.get("e7gz.report.attendance.capture_rate.venue").tag("venue_id", beta.toString())
                .gauge().value()).isEqualTo(100.0);

        metrics.publish(new AttendanceReports.Report(MARCH, null, b, List.of(
                new AttendanceReports.VenueFigures(beta, "Beta", b))));

        assertThat(registry.find("e7gz.report.attendance.capture_rate.venue").tag("venue_id", alpha.toString())
                .gauge()).as("a venue with no online booking in the window has no gauge").isNull();
        assertThat(registry.get("e7gz.report.attendance.capture_rate").gauge().value()).isEqualTo(100.0);
    }
}
