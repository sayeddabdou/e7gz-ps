package ps.e7gz.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.admin.internal.FailedJobs;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Background jobs that stopped after their last attempt, and their restart by a Platform Admin (arch 08 section 2.1;
 * E7-100, PO decisions 19 Oct and 26 Dec 2026).
 */
@RestController
@RequestMapping("/api/v1/admin/failed-jobs")
@Tag(name = "admin-failed-jobs")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminFailedJobController {

    private final FailedJobs jobs;
    private final ResponseMetaFactory meta;

    public AdminFailedJobController(FailedJobs jobs, ResponseMetaFactory meta) {
        this.jobs = jobs;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "adminListFailedJobs", summary = "Background jobs out of attempts, oldest failure first",
            description = "At most 200. Empty in normal operation.")
    public DataResponse<List<AdminFailedJob>> list(@AuthenticationPrincipal AuthenticatedSubject admin) {
        return meta.data(jobs.list().stream().map(AdminFailedJob::of).toList());
    }

    @PostMapping("/{jobId}/restart")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminRestartFailedJob", summary = "Put one FAILED job back in the queue",
            description = "The worker runs it again at once, with its attempts starting over. Audited "
                    + "(FAILED_JOB_RESTARTED) with the reason. A job that is not FAILED any more is "
                    + "ADMIN_ACTION_NOT_ALLOWED.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    @ApiError(status = 409, codes = ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED)
    public void restart(@AuthenticationPrincipal AuthenticatedSubject admin, @PathVariable UUID jobId,
                        @Valid @RequestBody RestartFailedJobRequest request) {
        jobs.restart(admin.id(), jobId, request.reason());
    }

    @Schema(name = "RestartFailedJobRequest")
    public record RestartFailedJobRequest(
            @NotBlank @Size(max = 500) @Schema(example = "The database was down; the booking must still start.")
            String reason) {
    }

    @Schema(name = "AdminFailedJob")
    public record AdminFailedJob(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID id,
            @NotNull @Schema(description = "Open text.", example = "BOOKING_START") String type,
            @NotNull @Schema(example = "BOOKING") String subjectType,
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e70") UUID subjectId,
            @NotNull @Schema(description = "When it should have run.", example = "2026-12-26T18:00:00Z") Instant dueAt,
            @NotNull @Schema(description = "When its last attempt failed.", example = "2026-12-26T18:12:00Z")
            Instant failedAt,
            @NotNull @Schema(example = "5") int attempts,
            @NotNull @Schema(description = "The class of the last error; the full text is in the log.",
                    example = "org.springframework.dao.QueryTimeoutException") String error) {

        static AdminFailedJob of(FailedJobs.FailedJob job) {
            return new AdminFailedJob(job.id(), job.type(), job.subjectType(), job.subjectId(), job.dueAt(),
                    job.failedAt(), job.attempts(), job.error());
        }
    }
}
