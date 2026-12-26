package ps.e7gz.admin.internal.abuse;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import ps.e7gz.admin.api.AdminAlertKind;
import ps.e7gz.admin.api.AdminAlertSeverity;
import ps.e7gz.admin.api.AdminAlerts;
import ps.e7gz.admin.api.NewAdminAlert;
import ps.e7gz.common.correlation.CorrelationId;

/**
 * Looks for the attendance abuse signals and raises an admin alert for each venue past a threshold (NFR-31, FR-ATT-28,
 * arch 11 section 5.6). An alert is all it can do: it reads in a {@code READ ONLY} transaction, and every consequence
 * is a Platform Admin's own action.
 *
 * <p>A signal is raised again for the same venue (and customer) only when a full window has passed since the last time,
 * acknowledged or not: until then it would be the same bookings again.
 */
@Component
@EnableConfigurationProperties(AbuseSignalProperties.class)
class AbuseSignals {

    private static final String RAISED = """
            SELECT EXISTS (
                SELECT 1 FROM admin.admin_alert
                 WHERE kind = :kind AND subject_type = 'VENUE' AND subject_id = :venue
                   AND payload->>'signal' = :signal
                   AND payload->>'userId' IS NOT DISTINCT FROM CAST(:user AS text)
                   AND (acknowledged_at IS NULL OR created_at > :from))""";

    /** {@code userId} and {@code total} are null when the signal has none. */
    private record Finding(AbuseSignal signal, UUID venueId, UUID userId, long matched, Long total) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final AdminAlerts alerts;
    private final AbuseSignalProperties thresholds;
    private final Clock clock;

    AbuseSignals(DataSource appDataSource, AdminAlerts alerts, AbuseSignalProperties thresholds, Clock clock) {
        this.jdbc = JdbcClient.create(appDataSource);
        JdbcTransactionManager transactions = new JdbcTransactionManager(appDataSource);
        transactions.setEnforceReadOnly(true);                       // SET TRANSACTION READ ONLY: the database refuses a write
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.alerts = alerts;
        this.thresholds = thresholds;
        this.clock = clock;
    }

    /** One look at the window that ends now. */
    void detect() {
        OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
        OffsetDateTime from = now.minus(Duration.ofDays(thresholds.windowDays()));
        List<Finding> findings = readOnly.execute(transaction -> {
            List<Finding> found = new ArrayList<>();
            for (AbuseSignal signal : AbuseSignal.values()) {
                found.addAll(find(signal, from, now));
            }
            found.removeIf(finding -> raised(finding, from));
            return found;
        });
        findings.forEach(finding -> alerts.raiseAfterRollback(alert(finding)));      // no transaction: raised at once
    }

    private List<Finding> find(AbuseSignal signal, OffsetDateTime from, OffsetDateTime now) {
        return jdbc.sql(signal.sql()).paramSource(new MapSqlParameterSource()
                        .addValue("from", from).addValue("now", now)
                        .addValue("checkInRatePercent", thresholds.checkInRatePercent())
                        .addValue("checkInRateMinBookings", thresholds.checkInRateMinBookings())
                        .addValue("checkInReversalPercent", thresholds.checkInReversalPercent())
                        .addValue("checkInReversalMin", thresholds.checkInReversalMin())
                        .addValue("verifiedAtVenueCustomers", thresholds.verifiedAtVenueCustomers())
                        .addValue("verifiedAtVenueBookings", thresholds.verifiedAtVenueBookings())
                        .addValue("lastMinuteCheckInPercent", thresholds.lastMinuteCheckInPercent())
                        .addValue("lastMinuteCheckInMin", thresholds.lastMinuteCheckInMin())
                        .addValue("lastMinuteSeconds", thresholds.lastMinuteSeconds())
                        .addValue("latePresentPercent", thresholds.latePresentPercent())
                        .addValue("latePresentMin", thresholds.latePresentMin())
                        .addValue("latePresentSameCustomer", thresholds.latePresentSameCustomer())
                        .addValue("latePresentReversals", thresholds.latePresentReversals())
                        .addValue("sameCustomerAttended", thresholds.sameCustomerAttended()))
                .query((rs, row) -> new Finding(signal, rs.getObject("venue_id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getLong("matched"),
                        rs.getObject("total", Long.class)))
                .list();
    }

    private boolean raised(Finding finding, OffsetDateTime from) {
        return Boolean.TRUE.equals(jdbc.sql(RAISED)
                .param("kind", AdminAlertKind.ADMIN_ATTENDANCE_ABUSE_SIGNAL.name())
                .param("venue", finding.venueId())
                .param("signal", finding.signal().name())
                .param("user", finding.userId() == null ? null : finding.userId().toString())
                .param("from", from)
                .query(Boolean.class).single());
    }

    /** Counts and ids only; what they mean, and what to do, is the Platform Admin's. */
    private NewAdminAlert alert(Finding finding) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("signal", finding.signal().name());
        payload.put("matched", finding.matched());
        if (finding.total() != null) {
            payload.put("total", finding.total());
        }
        if (finding.userId() != null) {
            payload.put("userId", finding.userId().toString());
        }
        payload.put("windowDays", thresholds.windowDays());
        return new NewAdminAlert(AdminAlertKind.ADMIN_ATTENDANCE_ABUSE_SIGNAL, AdminAlertSeverity.RISK, "VENUE",
                finding.venueId(), payload, CorrelationId.require());
    }
}
