package ps.e7gz.common.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import ps.e7gz.common.error.DatabaseErrorCodes;

/**
 * The technical metrics counted where something happens (arch 11 section 5.3; E7-100). They go to Micrometer's global
 * registry, which Spring Boot connects to the application's own, so a worker thread or a filter needs no registry
 * passed to it. Labels are closed sets - a code, a job type, a provider - never an ID, a phone number or a name.
 */
public final class OperationalMeters {

    public static final String API_ERRORS = "e7gz.api.errors";
    public static final String EXCLUSION_VIOLATIONS = "e7gz.db.exclusion.violations";
    public static final String JOB_FIRING_LAG = "e7gz.scheduler.firing.lag";
    public static final String JOB_RUNS = "e7gz.scheduler.runs";
    public static final String OUTBOX_DELIVERIES = "e7gz.outbox.deliveries";
    public static final String PROVIDER_REQUESTS = "e7gz.provider.requests";
    public static final String VENUE_DETAIL_VIEWS = "e7gz.venue.detail.views";
    public static final String STREAM_CLOSED = "e7gz.sse.closed";

    /** Around the budgets of arch 11 section 3 (1-3 s) and the alert limits of section 5.4 (30 s, 60 s). */
    private static final Duration[] LAG_BUCKETS = {Duration.ofMillis(500), Duration.ofSeconds(1),
            Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(30),
            Duration.ofSeconds(60), Duration.ofMinutes(5)};
    private static final Duration[] CALL_BUCKETS = {Duration.ofMillis(100), Duration.ofMillis(300),
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(10)};

    /** The outside services a message is handed to (arch 11 section 5.3, "Providers"). */
    public enum Provider {
        SMS, PUSH, WEB_PUSH, EMAIL
    }

    /** {@code FAILED}: the provider's fault or ours - the success rate counts it. {@code REFUSED}: this address is bad. */
    public enum ProviderOutcome {
        SENT, REFUSED, FAILED
    }

    private OperationalMeters() {
    }

    public static void apiError(String code) {
        counter(API_ERRORS, "API answers of 400 and above, by error code", "code", code).increment();
    }

    /**
     * Counts a refusal by an exclusion constraint (23P01, or the reservation guard that reports the same conflict) when
     * {@code failure} has one in its cause chain. A few are expected - two customers, one slot; a spike is contention.
     */
    public static void databaseRefusal(Throwable failure) {
        Optional<String> constraint = DatabaseErrorCodes.serverError(failure)
                .filter(e -> DatabaseErrorCodes.EXCLUSION_VIOLATION.equals(e.getSQLState())
                        || (e.getConstraint() != null && e.getConstraint().startsWith("gd_reservation_conflict")))
                .map(e -> e.getConstraint() == null ? "unknown" : e.getConstraint());
        constraint.ifPresent(name -> counter(EXCLUSION_VIOLATIONS,
                "Writes the database refused because they overlap a reservation or commitment", "constraint", name)
                .increment());
    }

    /** A deadline job was taken {@code lag} after its due instant and settled with {@code outcome}. */
    public static void jobSettled(String jobType, Duration lag, String outcome) {
        timer(JOB_FIRING_LAG, "Fired at minus due at", LAG_BUCKETS, "job_type", jobType).record(positive(lag));
        Counter.builder(JOB_RUNS).description("Deadline job runs").tag("job_type", jobType).tag("outcome", outcome)
                .register(Metrics.globalRegistry).increment();
    }

    /** One delivery attempt of an outbox event; how late it is comes from the database ({@link TechnicalMetrics}). */
    public static void eventDelivered(String outcome) {
        counter(OUTBOX_DELIVERIES, "Outbox delivery attempts", "outcome", outcome).increment();
    }

    /** Every outcome of the provider at zero, so the first failure after a start already changes its success rate. */
    public static void registerProvider(Provider provider) {
        for (ProviderOutcome outcome : ProviderOutcome.values()) {
            provider(provider, outcome);
        }
    }

    /** Times one call to a provider; a thrown failure is {@code FAILED} and goes on to the caller. */
    public static <T> T provider(Provider provider, Supplier<T> call, Function<T, ProviderOutcome> outcome) {
        long started = System.nanoTime();
        ProviderOutcome result = ProviderOutcome.FAILED;
        try {
            T answer = call.get();
            result = outcome.apply(answer);
            return answer;
        } finally {
            provider(provider, result).record(Duration.ofNanos(System.nanoTime() - started));
        }
    }

    private static Timer provider(Provider provider, ProviderOutcome outcome) {
        return timer(PROVIDER_REQUESTS, "Calls to the SMS, push and email providers", CALL_BUCKETS,
                "provider", provider.name(), "outcome", outcome.name());
    }

    /**
     * A customer opened a venue's details (PRD section 4.2, search-to-book conversion). Counted here only, with no table
     * behind it: the one business metric the database cannot give back (PO decision 26 Dec 2026).
     */
    public static void venueDetailViewed() {
        Counter.builder(VENUE_DETAIL_VIEWS).description("Venue detail reads by customers and guests")
                .register(Metrics.globalRegistry).increment();
    }

    public static void streamClosed() {
        Counter.builder(STREAM_CLOSED).description("Venue live streams that ended, whatever the cause")
                .register(Metrics.globalRegistry).increment();
    }

    private static Counter counter(String name, String description, String tag, String value) {
        return Counter.builder(name).description(description).tag(tag, value).register(Metrics.globalRegistry);
    }

    private static Timer timer(String name, String description, Duration[] buckets, String... tags) {
        return Timer.builder(name).description(description).tags(tags).serviceLevelObjectives(buckets)
                .register(Metrics.globalRegistry);
    }

    private static Duration positive(Duration lag) {
        return lag.isNegative() ? Duration.ZERO : lag;
    }
}
