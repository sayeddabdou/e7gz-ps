package ps.e7gz.attendance.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import ps.e7gz.common.validation.ReportPeriod;
import ps.e7gz.inventory.availability.api.BusinessDates;
import ps.e7gz.scheduling.api.Recurrence;
import ps.e7gz.scheduling.api.RecurringJob;

/**
 * The FR-AUD-12 scheduled reporting query (arch 13, arch 01 §14 A5; E7-104 D9): a recurring system job of the worker
 * profile on {@code technical.scheduled_job} (E7-40) that recomputes the attendance mix and the capture rate of every
 * venue over the last {@value #WINDOW_DAYS} business dates and publishes them as {@link AttendanceMetrics}. "Today" is
 * the injected Clock's date in {@link BusinessDates#FALLBACK_ZONE} (one city). Read-only, so safe to repeat.
 */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
class AttendanceMetricsJob {

    static final String TYPE = "ATTENDANCE_REPORT_METRICS";
    static final int WINDOW_DAYS = 30;

    @Bean
    AttendanceMetrics attendanceMetrics(MeterRegistry registry,
            @Value("${e7gz.reports.metrics.refresh-every:15m}") Duration every) {
        return new AttendanceMetrics(registry, every);
    }

    @Bean
    RecurringJob attendanceReportMetricsJob(AttendanceReports reports, AttendanceMetrics metrics, Clock clock,
                                            @Value("${e7gz.reports.metrics.refresh-every:15m}") Duration every) {
        return new RecurringJob(TYPE, Recurrence.every(every), () -> {
            LocalDate today = clock.instant().atZone(BusinessDates.FALLBACK_ZONE).toLocalDate();
            metrics.publish(reports.everyVenue(ReportPeriod.trailing(today, WINDOW_DAYS)));
        });
    }
}
