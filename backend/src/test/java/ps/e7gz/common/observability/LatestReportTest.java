package ps.e7gz.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** E7-100: with two workers, the one that did not run the job lately must not show old figures beside the new ones. */
class LatestReportTest {

    private final AtomicLong nanos = new AtomicLong();
    private final LatestReport<String> report = new LatestReport<>(Duration.ofMinutes(15), nanos::get);

    @Test
    void aReportIsShownUntilTwoRunsAreMissed() {
        assertThat(report.get()).isNull();

        report.publish("first");
        nanos.addAndGet(Duration.ofMinutes(30).toNanos());
        assertThat(report.get()).isEqualTo("first");

        nanos.incrementAndGet();
        assertThat(report.get()).isNull();

        report.publish("second");
        assertThat(report.get()).isEqualTo("second");
    }

    @Test
    void theRowsOfAnOldReportGoWithIt() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        report.publish("first");
        new ReportGauges.CountRows(registry, "test.counts", "counts").replace(Map.of(Tags.of("a", "1"), 7L), report);
        new ReportGauges.PercentRows(registry, "test.percents", "percents")
                .replace(Map.of(Tags.of("a", "1"), new ReportGauges.Ratio(1, 4)), report);
        assertThat(registry.get("test.counts").gauge().value()).isEqualTo(7.0);
        assertThat(registry.get("test.percents").gauge().value()).isEqualTo(25.0);

        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThat(registry.get("test.counts").gauge().value()).isNaN();
        assertThat(registry.get("test.percents").gauge().value()).isNaN();
    }
}
