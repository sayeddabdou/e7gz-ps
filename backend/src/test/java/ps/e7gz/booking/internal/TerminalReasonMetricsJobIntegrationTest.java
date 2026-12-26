package ps.e7gz.booking.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.reports.ReportSeed.booking;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ps.e7gz.scheduling.api.RecurringJob;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-104 (D9): one run of {@code BOOKING_REPORT_METRICS} reads every venue's last 30 business dates on the app
 * connection and publishes them. January 2050 is this class's own; "today" is 20 January Cairo, so 22 December 2049 to
 * 20 January 2050 is in and 21 January is not.
 */
class TerminalReasonMetricsJobIntegrationTest extends IntegrationTest {

    @Autowired TerminalReasonReports reports;

    @Test
    void oneRunPublishesTheTrailingThirtyBusinessDates() {
        ReportSeed.Venue venue = ReportSeed.venue("Metrics Venue");
        booking(venue, "ONLINE", "COMPLETED", null, "2050-01-15");
        booking(venue, "ONLINE", "CANCELLED", "USER_BANNED", "2050-01-20");
        booking(venue, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2049-12-22");
        booking(venue, "ONLINE", "CANCELLED", "CUSTOMER_CANCELLED", "2049-12-21");
        booking(venue, "ONLINE", "COMPLETED", null, "2050-01-21");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TerminalReasonMetrics metrics = new TerminalReasonMetrics(registry, Duration.ofMinutes(15));
        ZoneId cairo = ZoneId.of("Africa/Cairo");
        Clock clock = Clock.fixed(LocalDateTime.parse("2050-01-20T23:30").atZone(cairo).toInstant(), cairo);

        RecurringJob job = new TerminalReasonMetricsJob().bookingReportMetricsJob(reports, metrics, clock,
                Duration.ofMinutes(15));
        job.work().run();

        assertThat(job.type()).isEqualTo("BOOKING_REPORT_METRICS");
        assertThat(registry.get("e7gz.report.terminal.bookings").gauge().value()).isEqualTo(3);
        assertThat(registry.get("e7gz.report.terminal.by_cause").tag("cause", "PLATFORM").gauge().value())
                .isEqualTo(1);
        assertThat(registry.get("e7gz.report.terminal.by_cause").tag("cause", "CUSTOMER").gauge().value())
                .isEqualTo(1);
    }
}
