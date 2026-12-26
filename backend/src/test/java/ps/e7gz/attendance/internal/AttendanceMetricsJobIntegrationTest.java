package ps.e7gz.attendance.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.reports.ReportSeed.attendance;
import static ps.e7gz.support.reports.ReportSeed.booking;
import static ps.e7gz.support.reports.ReportSeed.transition;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ps.e7gz.scheduling.api.RecurringJob;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-104 (D9): one run of {@code ATTENDANCE_REPORT_METRICS} reads every venue's last 30 business dates on the app
 * connection and publishes the capture rate overall and for the venue. February 2050 is this class's own; no other
 * test plants a booking from 22 December 2049 to 20 January 2050 (the booking job test's window).
 */
class AttendanceMetricsJobIntegrationTest extends IntegrationTest {

    @Autowired AttendanceReports reports;

    @Test
    void oneRunPublishesTheCaptureRateOfEachVenue() {
        ReportSeed.Venue venue = ReportSeed.venue("Metrics Attendance Venue");
        reachedActive(venue, "ATTENDED", "2050-02-10");
        reachedActive(venue, "ATTENDANCE_UNCONFIRMED", "2050-02-11");
        reachedActive(venue, "ATTENDED", "2050-02-25");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AttendanceMetrics metrics = new AttendanceMetrics(registry, Duration.ofMinutes(15));
        ZoneId cairo = ZoneId.of("Africa/Cairo");
        Clock clock = Clock.fixed(LocalDateTime.parse("2050-02-12T12:00").atZone(cairo).toInstant(), cairo);

        RecurringJob job = new AttendanceMetricsJob().attendanceReportMetricsJob(reports, metrics, clock,
                Duration.ofMinutes(15));
        job.work().run();

        assertThat(job.type()).isEqualTo("ATTENDANCE_REPORT_METRICS");
        assertThat(registry.get("e7gz.report.attendance.capture_rate.venue").tag("venue_id", venue.id().toString())
                .gauge().value()).as("25 February is after today").isEqualTo(50.0);
    }

    private static void reachedActive(ReportSeed.Venue venue, String result, String businessDate) {
        UUID id = booking(venue, "ONLINE", "COMPLETED", null, businessDate);
        transition(id, 1, "CONFIRMED", "ACTIVE", null);
        transition(id, 2, "ACTIVE", "COMPLETED", null);
        attendance(id, result);
    }
}
