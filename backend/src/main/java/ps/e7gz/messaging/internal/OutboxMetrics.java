package ps.e7gz.messaging.internal;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.observability.CachedRead;
import ps.e7gz.common.observability.ReportGauges;
import ps.e7gz.messaging.api.IntegrationEvents;

/**
 * The outbox metrics of arch 11 section 5.3 and the state behind its Sev-2 rule (section 5.4; E7-100): read when a
 * scrape asks, by the api too, so an outbox nobody dispatches is seen while the worker is down. An event no consumer
 * takes waits for good ({@link ConsumerRegistry}); {@link IntegrationEvents#WITHOUT_CONSUMER} keeps it out of the lag.
 */
@Component
class OutboxMetrics {

    private static final Duration KEEP = Duration.ofSeconds(10);

    private static final String STATE = """
            SELECT count(*) FILTER (WHERE state = 'PENDING') AS pending,
                   count(*) FILTER (WHERE state = 'DEAD_LETTER') AS dead_letters,
                   coalesce(extract(epoch FROM now() - min(next_attempt_at) FILTER (
                       WHERE state = 'PENDING' AND next_attempt_at <= now())), 0) * 1000 AS lag_ms
              FROM technical.outbox_event
             WHERE state IN ('PENDING', 'DEAD_LETTER') AND event_type <> ALL(:unconsumed)""";

    record State(long pending, long deadLetters, Duration lag) {
    }

    private final JdbcClient jdbc;

    OutboxMetrics(DataSource appDataSource, MeterRegistry registry) {
        this.jdbc = JdbcClient.create(appDataSource);
        Supplier<State> state = new CachedRead<>("outbox", KEEP, this::state);
        ReportGauges.count(registry, "e7gz.outbox.pending", "Outbox events waiting to be dispatched", Tags.empty(),
                of(state, State::pending));
        ReportGauges.count(registry, "e7gz.outbox.dead.letters", "Outbox events in DEAD_LETTER", Tags.empty(),
                of(state, State::deadLetters));
        ReportGauges.seconds(registry, "e7gz.outbox.lag", "How late the oldest due outbox event is", Tags.empty(),
                of(state, State::lag));
    }

    private State state() {
        return jdbc.sql(STATE).param("unconsumed", IntegrationEvents.WITHOUT_CONSUMER.toArray(String[]::new))
                .query((rs, row) -> new State(rs.getLong("pending"), rs.getLong("dead_letters"),
                        Duration.ofMillis(rs.getLong("lag_ms")))).single();
    }

    private static <V> Supplier<V> of(Supplier<State> read, Function<State, V> value) {
        return () -> {
            State state = read.get();
            return state == null ? null : value.apply(state);
        };
    }
}
