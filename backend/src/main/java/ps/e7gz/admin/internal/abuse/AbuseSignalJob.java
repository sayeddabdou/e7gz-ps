package ps.e7gz.admin.internal.abuse;

import java.time.LocalTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import ps.e7gz.scheduling.api.RecurringJob;
import ps.e7gz.scheduling.api.Recurrence;

/** Looks for the abuse signals once a night on the worker, after the night's sessions (arch 11 section 5.6; E7-100). */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
class AbuseSignalJob {

    static final String TYPE = "ABUSE_SIGNALS";

    @Bean
    RecurringJob abuseSignalDetectionJob(AbuseSignals signals,
                                         @Value("${e7gz.abuse-signals.run-at:04:30}") LocalTime at) {
        return new RecurringJob(TYPE, Recurrence.nightlyAt(at), signals::detect);
    }
}
