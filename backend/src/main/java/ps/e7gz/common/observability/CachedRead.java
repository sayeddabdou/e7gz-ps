package ps.e7gz.common.observability;

import java.time.Duration;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One database read shared by many gauges (E7-100): the first gauge a scrape asks reads, the others get the same answer
 * until it is {@code keep} old. Nothing runs when nobody scrapes. A read that fails is logged and answers null - the
 * gauges show NaN - until the next one.
 */
public final class CachedRead<T> implements Supplier<T> {

    private static final Logger log = LoggerFactory.getLogger(CachedRead.class);

    private final String name;
    private final long keepNanos;
    private final Supplier<T> read;
    private boolean done;
    private long readAt;
    private T value;

    public CachedRead(String name, Duration keep, Supplier<T> read) {
        this.name = name;
        this.keepNanos = keep.toNanos();
        this.read = read;
    }

    @Override
    public synchronized T get() {
        if (!done || System.nanoTime() - readAt > keepNanos) {
            try {
                value = read.get();
            } catch (RuntimeException failure) {
                log.warn("The {} metrics could not be read", name, failure);
                value = null;
            }
            done = true;
            readAt = System.nanoTime();
        }
        return value;
    }
}
