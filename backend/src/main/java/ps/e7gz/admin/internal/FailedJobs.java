package ps.e7gz.admin.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.audit.api.AuditActor;
import ps.e7gz.audit.api.AuditRecord;
import ps.e7gz.audit.api.AuditWriter;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.persistence.DataSourceConfig;
import ps.e7gz.scheduling.api.ScheduledJobs;

/**
 * Deadline jobs that used up their attempts, and the Platform Admin's restart of one (E7-100; PO decisions 19 Oct and 26
 * Dec 2026: any type, a mandatory reason, audited). A restart only puts the job back in the queue at its own due time -
 * already past, so the worker takes it at once; what it then does is decided by the job, which reads the current state
 * under its own locks and does nothing when there is nothing left to do.
 */
@Component
public class FailedJobs {

    /** The oldest failures first; more than this at once is an incident, not a list to click through. */
    static final int MAX_LISTED = 200;
    /** {@code last_error} begins with the exception class; its message may quote data, so only the class is shown. */
    private static final String COLUMNS = """
            j.id, j.type, j.subject_type, j.subject_id, j.due_at, j.completed_at, j.attempt, j.status,
            split_part(coalesce(j.last_error, ''), ':', 1) AS error, j.idempotency_key""";

    public record FailedJob(UUID id, String type, String subjectType, UUID subjectId, Instant dueAt, Instant failedAt,
                            int attempts, String error) {
    }

    private record Row(FailedJob job, String status, String key) {
    }

    private final JdbcClient jdbc;
    private final CommandRunner runner;
    private final ScheduledJobs jobs;
    private final AuditWriter audit;

    FailedJobs(@Qualifier(DataSourceConfig.ADMIN_DATA_SOURCE) DataSource adminDataSource, CommandRunner runner,
               ScheduledJobs jobs, AuditWriter audit) {
        this.jdbc = JdbcClient.create(adminDataSource);
        this.runner = runner;
        this.jobs = jobs;
        this.audit = audit;
    }

    public List<FailedJob> list() {
        return jdbc.sql("SELECT " + COLUMNS + """

                          FROM technical.scheduled_job j
                         WHERE j.status = 'FAILED'
                         ORDER BY j.completed_at, j.id
                         LIMIT :limit""")
                .param("limit", MAX_LISTED).query(rows()).list().stream().map(Row::job).toList();
    }

    /**
     * An unknown id is {@code NOT_FOUND}; a job that is not FAILED - another admin restarted it first - is
     * {@code ADMIN_ACTION_NOT_ALLOWED}; a blank reason is {@code VALIDATION_FAILED}.
     */
    public void restart(UUID adminId, UUID jobId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "reason");
        }
        runner.run(new Restart(adminId, jobId, reason.strip(), CorrelationId.require()));
    }

    private final class Restart implements Command<Void> {

        private final UUID adminId;
        private final UUID jobId;
        private final String reason;
        private final UUID correlationId;

        Restart(UUID adminId, UUID jobId, String reason, UUID correlationId) {
            this.adminId = Objects.requireNonNull(adminId, "adminId");
            this.jobId = Objects.requireNonNull(jobId, "jobId");
            this.reason = reason;
            this.correlationId = correlationId;
        }

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.A_NEW_ACTIVITY_MARKETPLACE;           // no Venue in scope (ADR-022)
        }

        @Override
        public CommandScope scope() {
            return CommandScope.admin(adminId, correlationId, LockSet.empty());
        }

        /** Decided under the row lock the database function also takes, so two admins at once get one winner. */
        @Override
        public Void execute(CommandContext context) {
            Row row = context.jdbc().sql("SELECT " + COLUMNS + """

                              FROM technical.scheduled_job j WHERE j.id = :id FOR UPDATE""")
                    .param("id", jobId).query(rows()).optional()
                    .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND));
            if (!"FAILED".equals(row.status())) {
                throw new ApiException(ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED);
            }
            jobs.rearm(context, row.key(), row.job().dueAt());
            audit.write(context, AuditRecord.builder(AdminAuditAction.FAILED_JOB_RESTARTED, AuditActor.admin(adminId),
                            jobId, correlationId)
                    .reason(reason)
                    .stateChange("FAILED", "PENDING")
                    .payload(Map.of("jobType", row.job().type(), "subjectId", row.job().subjectId()))
                    .build());
            return null;
        }
    }

    private static RowMapper<Row> rows() {
        return (rs, row) -> new Row(new FailedJob(rs.getObject("id", UUID.class), rs.getString("type"),
                rs.getString("subject_type"), rs.getObject("subject_id", UUID.class),
                rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                instant(rs.getObject("completed_at", OffsetDateTime.class)), rs.getInt("attempt"),
                rs.getString("error")), rs.getString("status"), rs.getString("idempotency_key"));
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
