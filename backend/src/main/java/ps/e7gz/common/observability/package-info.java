/**
 * What every process reports about itself (arch 11 section 5; E7-100): JSON log lines through the redaction allowlist
 * ({@code RedactedLogFormatter}), the operational counters ({@code OperationalMeters}) and the technical gauges read
 * from the database ({@code TechnicalMetrics}). A figure or signal that needs a module lives in that module: business
 * figures and abuse signals in {@code admin.internal}, the outbox in {@code messaging}. The alert rules and dashboards
 * are in {@code infra/monitoring}.
 * <p>Filled by: E7-100.
 */
package ps.e7gz.common.observability;
