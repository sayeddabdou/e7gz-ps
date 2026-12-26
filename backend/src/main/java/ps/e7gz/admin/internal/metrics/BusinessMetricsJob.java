package ps.e7gz.admin.internal.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import ps.e7gz.scheduling.api.RecurringJob;
import ps.e7gz.scheduling.api.Recurrence;

/**
 * Recomputes the business metrics over the last {@value #WINDOW_DAYS} days, on the same timetable as the report metrics
 * of E7-104 (arch 11 section 5.2; E7-100). Read-only, so safe to repeat.
 */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
class BusinessMetricsJob {

    static final String TYPE = "BUSINESS_METRICS";
    static final int WINDOW_DAYS = 30;

    @Bean
    BusinessMetrics businessMetrics(MeterRegistry registry,
                                    @Value("${e7gz.reports.metrics.refresh-every:15m}") Duration every) {
        return new BusinessMetrics(registry, WINDOW_DAYS, every);
    }

    @Bean
    RecurringJob businessMetricsRefreshJob(BusinessFigures figures, BusinessMetrics metrics, Clock clock,
                                           @Value("${e7gz.reports.metrics.refresh-every:15m}") Duration every) {
        return new RecurringJob(TYPE, Recurrence.every(every),
                () -> metrics.publish(figures.read(clock.instant(), Duration.ofDays(WINDOW_DAYS))));
    }
}
