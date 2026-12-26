package ps.e7gz.admin.internal.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminAlertKind;
import ps.e7gz.common.observability.CachedRead;
import ps.e7gz.common.observability.ReportGauges;
import ps.e7gz.inventory.sweep.api.InvariantCheck;

/**
 * Admin alerts nobody has acknowledged yet, by kind, and by invariant for the findings of the nightly sweep. This is
 * what the Sev-1 rules of arch 11 section 5.4 fire on: the alert row holds the diagnostic payload, the pager only says
 * that there is one, and it stops when a Platform Admin acknowledges it.
 */
@Component
class OpenAlertMetrics {

    private static final Duration KEEP = Duration.ofSeconds(10);

    private static final String OPEN = """
            SELECT kind, coalesce(payload->>'invariant', '') AS invariant, count(*) AS alerts
              FROM admin.admin_alert
             WHERE acknowledged_at IS NULL
             GROUP BY 1, 2""";

    private record Key(String kind, String invariant) {
    }

    private final JdbcClient jdbc;

    OpenAlertMetrics(DataSource appDataSource, MeterRegistry registry, List<InvariantCheck> checks) {
        this.jdbc = JdbcClient.create(appDataSource);
        Supplier<Map<Key, Long>> open = new CachedRead<>("admin alert", KEEP, this::open);
        for (AdminAlertKind kind : AdminAlertKind.values()) {
            if (kind != AdminAlertKind.INVARIANT_VIOLATION) {
                gauge(registry, open, new Key(kind.name(), ""));
            }
        }
        for (InvariantCheck check : checks) {
            gauge(registry, open, new Key(AdminAlertKind.INVARIANT_VIOLATION.name(), check.invariant()));
        }
    }

    private static void gauge(MeterRegistry registry, Supplier<Map<Key, Long>> open, Key key) {
        ReportGauges.count(registry, "e7gz.admin.alerts.open", "Admin alerts not acknowledged yet",
                Tags.of("kind", key.kind(), "invariant", key.invariant()), () -> {
                    Map<Key, Long> all = open.get();
                    return all == null ? null : all.getOrDefault(key, 0L);
                });
    }

    private Map<Key, Long> open() {
        Map<Key, Long> counts = new HashMap<>();
        jdbc.sql(OPEN).query(rs -> {
            counts.put(new Key(rs.getString("kind"), rs.getString("invariant")), rs.getLong("alerts"));
        });
        return counts;
    }
}
