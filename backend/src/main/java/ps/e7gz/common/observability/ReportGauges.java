package ps.e7gz.common.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Gauges for the business metrics of the reporting jobs (NFR-27, arch 11 §5.2; E7-104 D9). A module hands over exact
 * counts only - a {@code Long}, or a {@link Ratio} of two - and the conversion to Micrometer's double happens here,
 * outside the domain packages that may hold no float or double (NFR-25). A null value (no report published yet) or a
 * ratio over zero is NaN. Each gauge holds its supplier strongly: Micrometer's default is a weak reference, and the
 * suppliers are lambdas nobody else holds (E7-104 final review). The exact figures stay the admin reports' own.
 */
public final class ReportGauges {

    private ReportGauges() {
    }

    /** Two exact counts; a percent gauge shows {@code numerator ÷ denominator × 100}. */
    public record Ratio(long numerator, long denominator) {
    }

    /** A gauge showing the count the supplier returns now. */
    public static void count(MeterRegistry registry, String name, String description, Tags tags,
                             Supplier<Long> count) {
        Objects.requireNonNull(count, "count");
        Gauge.builder(name, count, ReportGauges::countValue).description(description).tags(tags)
                .strongReference(true).register(registry);
    }

    /** A gauge showing the ratio the supplier returns now, in percent. */
    public static void percent(MeterRegistry registry, String name, String description, Tags tags,
                               Supplier<Ratio> ratio) {
        Objects.requireNonNull(ratio, "ratio");
        Gauge.builder(name, ratio, s -> percentValue(s.get())).description(description).tags(tags)
                .strongReference(true)
                .register(registry);
    }

    /** A gauge showing {@code numerator ÷ denominator} as it is (e.g. requests per customer). */
    public static void ratio(MeterRegistry registry, String name, String description, Tags tags,
                             Supplier<Ratio> ratio) {
        Objects.requireNonNull(ratio, "ratio");
        Gauge.builder(name, ratio, s -> percentValue(s.get()) / 100.0).description(description).tags(tags)
                .strongReference(true)
                .register(registry);
    }

    /** A gauge showing the duration the supplier returns now, in seconds. */
    public static void seconds(MeterRegistry registry, String name, String description, Tags tags,
                               Supplier<Duration> duration) {
        Objects.requireNonNull(duration, "duration");
        Gauge.builder(name, duration, s -> secondsValue(s.get())).description(description).tags(tags)
                .baseUnit("seconds").strongReference(true).register(registry);
    }

    /** One count gauge per tag set, the whole set replaced on each {@link #replace}. */
    public static final class CountRows {

        private final MultiGauge rows;

        public CountRows(MeterRegistry registry, String name, String description) {
            this.rows = MultiGauge.builder(name).description(description).register(registry);
        }

        /** These rows of {@code report} and no others, NaN once it is no longer current. */
        public void replace(Map<Tags, Long> counts, LatestReport<?> report) {
            rows.register(counts.entrySet().stream()
                    .map(e -> MultiGauge.Row.of(e.getKey(),
                            () -> report.get() == null ? Double.NaN : (Number) e.getValue())).toList(), true);
        }
    }

    /** One percent gauge per tag set, the whole set replaced on each {@link #replace}. */
    public static final class PercentRows {

        private final MultiGauge rows;

        public PercentRows(MeterRegistry registry, String name, String description) {
            this.rows = MultiGauge.builder(name).description(description).register(registry);
        }

        /** These rows of {@code report} and no others, NaN once it is no longer current. */
        public void replace(Map<Tags, Ratio> ratios, LatestReport<?> report) {
            rows.register(ratios.entrySet().stream()
                    .map(e -> MultiGauge.Row.of(e.getKey(),
                            () -> report.get() == null ? Double.NaN : percentValue(e.getValue())))
                    .toList(), true);
        }
    }

    private static double countValue(Supplier<Long> count) {
        Long value = count.get();
        return value == null ? Double.NaN : value;
    }

    private static double secondsValue(Duration duration) {
        return duration == null ? Double.NaN : duration.toMillis() / 1000.0;
    }

    private static double percentValue(Ratio ratio) {
        return ratio == null || ratio.denominator() == 0 ? Double.NaN
                : 100.0 * ratio.numerator() / ratio.denominator();
    }
}
