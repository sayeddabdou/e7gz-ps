package ps.e7gz.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/**
 * E7-104 (final review): a gauge holds its value supplier strongly, so it still reads the supplier after a garbage
 * collection - Micrometer's default is a weak reference, and a lambda nobody else holds would turn the gauge to NaN.
 */
class ReportGaugesTest {

    @Test
    void theGaugesSurviveAGarbageCollection() throws InterruptedException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Long seven = Long.valueOf(System.nanoTime() > 0 ? 7 : 8);        // captured: a new lambda object, as in the modules
        ReportGauges.count(registry, "test.count", "a count", Tags.empty(), () -> seven);
        ReportGauges.percent(registry, "test.percent", "a percent", Tags.empty(),
                () -> new ReportGauges.Ratio(seven - 6, 4));

        for (int i = 0; i < 5; i++) {
            System.gc();
            Thread.sleep(20);
        }

        assertThat(registry.get("test.count").gauge().value()).isEqualTo(7.0);
        assertThat(registry.get("test.percent").gauge().value()).isEqualTo(25.0);
    }

    @Test
    void noValueOrNothingToDivideByIsNaN() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReportGauges.count(registry, "test.none", "no value", Tags.empty(), () -> null);
        ReportGauges.percent(registry, "test.zero", "over zero", Tags.empty(), () -> new ReportGauges.Ratio(0, 0));

        assertThat(registry.get("test.none").gauge().value()).isNaN();
        assertThat(registry.get("test.zero").gauge().value()).isNaN();
    }
}
