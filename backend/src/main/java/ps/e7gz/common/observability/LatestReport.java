package ps.e7gz.common.observability;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The last report a recurring metrics job published in this process, for as long as it is current; null before the
 * first and once it is {@code validFor} old. With two workers (arch 12 section 1) each run of the job lands on one of
 * them: without the limit the other would go on showing its old figures beside the new ones (E7-100).
 */
public final class LatestReport<T> implements Supplier<T> {

    /** A job may miss one run - a restart, one failure - before its figures disappear. */
    private static final int RUNS = 2;

    private record Published<T>(T report, long at) {
    }

    private final long validForNanos;
    private final LongSupplier nanoTime;
    private volatile Published<T> last;

    /** @param refreshEvery how often the job publishes */
    public LatestReport(Duration refreshEvery) {
        this(refreshEvery, System::nanoTime);
    }

    LatestReport(Duration refreshEvery, LongSupplier nanoTime) {
        this.validForNanos = refreshEvery.multipliedBy(RUNS).toNanos();
        this.nanoTime = nanoTime;
    }

    public void publish(T report) {
        last = new Published<>(Objects.requireNonNull(report, "report"), nanoTime.getAsLong());
    }

    @Override
    public T get() {
        Published<T> published = last;
        return published == null || nanoTime.getAsLong() - published.at() > validForNanos ? null : published.report();
    }
}
