package ps.e7gz.common.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The technical metrics that are a state of the database (arch 11 section 5.3) and the state the Sev-2 and Sev-3 rules
 * of section 5.4 look at. Read when a scrape asks, at most once every {@link #KEEP}, by <b>every</b> process: the api
 * must still see that jobs are late when it is the worker that died.
 *
 * <p>Read-only counts and ages; no ID, name or phone ever becomes a label.
 */
@Component
public class TechnicalMetrics {

    static final Duration KEEP = Duration.ofSeconds(10);
    private static final int QUERY_TIMEOUT_SECONDS = 5;
    private static final int SLOW_QUERY_SECONDS = 1;

    static final List<String> CHANNELS = List.of("IN_APP", "PUSH", "EMAIL", "SMS");
    static final List<String> DELIVERY_STATUSES = List.of("PENDING", "SENT", "FAILED", "DEAD_LETTER");

    /** A job is late from its due instant, whoever should have taken it; a lease that ran out is late too. */
    private static final String JOBS = """
            SELECT count(*) FILTER (WHERE status = 'PENDING' AND due_at <= now()) AS due,
                   count(*) FILTER (WHERE status = 'LEASED') AS leased,
                   count(*) FILTER (WHERE (status = 'PENDING' AND attempt > 0)
                                      OR (status = 'LEASED' AND attempt > 1)) AS retrying,
                   count(*) FILTER (WHERE status = 'FAILED') AS failed,
                   coalesce(extract(epoch FROM now() - min(due_at) FILTER (
                       WHERE (status = 'PENDING' AND due_at <= now())
                          OR (status = 'LEASED' AND leased_until <= now()))), 0) * 1000 AS lag_ms
              FROM technical.scheduled_job
             WHERE status IN ('PENDING', 'LEASED', 'FAILED')""";

    private static final String OPERATIONS = """
            SELECT (SELECT count(*) FROM operations.emergency
                     WHERE status = 'AWAITING_CONFIRMATION' AND expected_end_at <= now()) AS emergencies,
                   (SELECT count(*) FROM operations.owner_review
                     WHERE resolved_at IS NULL AND entered_at < now() - interval '24 hours') AS owner_reviews""";

    private static final String DELIVERIES = """
            SELECT channel, status, count(*) AS deliveries
              FROM notification.notification_delivery
             WHERE created_at > now() - interval '24 hours'
             GROUP BY channel, status""";

    /** Another role's query text and state are hidden from the application's role; its own sessions are the app pool. */
    private static final String SESSIONS = """
            SELECT (SELECT count(*) FROM pg_locks WHERE NOT granted) AS waiting,
                   (SELECT count(*) FROM pg_stat_activity
                     WHERE datname = current_database() AND state = 'active' AND pid <> pg_backend_pid()
                       AND query_start < clock_timestamp() - make_interval(secs => :slow)) AS slow""";

    /** {@code lag} is how late the oldest job due now is: zero when none is. */
    record Jobs(long due, long leased, long retrying, long failed, Duration lag) {
    }

    record Operations(long emergenciesOverdue, long ownerReviewsOverdue) {
    }

    record Sessions(long waiting, long slow) {
    }

    record Channel(String name, String status) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    TechnicalMetrics(DataSource appDataSource, MeterRegistry registry, Clock clock) {
        JdbcTemplate template = new JdbcTemplate(appDataSource);
        template.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        this.jdbc = JdbcClient.create(template);
        this.clock = clock;

        Supplier<Jobs> jobs = new CachedRead<>("scheduler", KEEP, this::jobs);
        count(registry, "e7gz.scheduler.jobs.due", "Deadline jobs due now and not taken yet", jobs, Jobs::due);
        count(registry, "e7gz.scheduler.jobs.leased", "Deadline jobs a worker holds", jobs, Jobs::leased);
        count(registry, "e7gz.scheduler.jobs.retrying", "Waiting or held jobs whose earlier attempt failed", jobs,
                Jobs::retrying);
        count(registry, "e7gz.scheduler.jobs.failed", "Jobs out of attempts: a Platform Admin must restart them", jobs,
                Jobs::failed);
        seconds(registry, "e7gz.scheduler.lag", "How late the oldest due job is", jobs, Jobs::lag);

        Supplier<Operations> operations = new CachedRead<>("operations", KEEP, this::operations);
        count(registry, "e7gz.emergencies.overdue", "Emergencies AWAITING_CONFIRMATION past their expected end",
                operations, Operations::emergenciesOverdue);
        count(registry, "e7gz.owner.reviews.overdue", "Resources under Owner Review for more than 24 hours",
                operations, Operations::ownerReviewsOverdue);

        Supplier<Map<Channel, Long>> deliveries = new CachedRead<>("notification delivery", KEEP, this::deliveries);
        for (String channel : CHANNELS) {
            for (String status : DELIVERY_STATUSES) {
                Channel key = new Channel(channel, status);
                ReportGauges.count(registry, "e7gz.notification.deliveries", "Deliveries of the last 24 hours",
                        Tags.of("channel", channel, "status", status),
                        of(deliveries, all -> all.getOrDefault(key, 0L)));
            }
        }

        Supplier<Sessions> sessions = new CachedRead<>("database session", KEEP, this::sessions);
        count(registry, "e7gz.db.lock.waits", "Locks a session is waiting for", sessions, Sessions::waiting);
        count(registry, "e7gz.db.slow.queries", "Queries of the application role running for over a second", sessions,
                Sessions::slow);

        ReportGauges.seconds(registry, "e7gz.clock.skew",
                "This host's clock against the database's, whichever is ahead (NFR-10)", Tags.empty(),
                new CachedRead<>("clock", KEEP, this::skew));
    }

    private Jobs jobs() {
        return jdbc.sql(JOBS).query((rs, row) -> new Jobs(rs.getLong("due"), rs.getLong("leased"),
                rs.getLong("retrying"), rs.getLong("failed"), Duration.ofMillis(rs.getLong("lag_ms")))).single();
    }

    private Operations operations() {
        return jdbc.sql(OPERATIONS).query((rs, row) -> new Operations(rs.getLong("emergencies"),
                rs.getLong("owner_reviews"))).single();
    }

    private Map<Channel, Long> deliveries() {
        Map<Channel, Long> counts = new HashMap<>();
        jdbc.sql(DELIVERIES).query(rs -> {
            counts.put(new Channel(rs.getString("channel"), rs.getString("status")), rs.getLong("deliveries"));
        });
        return counts;
    }

    private Sessions sessions() {
        return jdbc.sql(SESSIONS).param("slow", SLOW_QUERY_SECONDS)
                .query((rs, row) -> new Sessions(rs.getLong("waiting"), rs.getLong("slow"))).single();
    }

    /** The database's instant against the middle of the round trip that read it, so a slow network is not a skew. */
    private Duration skew() {
        Instant before = clock.instant();
        Instant database = jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single().toInstant();
        Instant middle = before.plus(Duration.between(before, clock.instant()).dividedBy(2));
        return Duration.between(database, middle).abs();
    }

    private static <T> void count(MeterRegistry registry, String name, String description, Supplier<T> read,
                                  Function<T, Long> value) {
        ReportGauges.count(registry, name, description, Tags.empty(), of(read, value));
    }

    private static <T> void seconds(MeterRegistry registry, String name, String description, Supplier<T> read,
                                    Function<T, Duration> value) {
        ReportGauges.seconds(registry, name, description, Tags.empty(), of(read, value));
    }

    private static <T, V> Supplier<V> of(Supplier<T> read, Function<T, V> value) {
        return () -> {
            T all = read.get();
            return all == null ? null : value.apply(all);
        };
    }
}
