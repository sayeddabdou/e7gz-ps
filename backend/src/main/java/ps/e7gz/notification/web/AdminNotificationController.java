package ps.e7gz.notification.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.NotImplementedYet;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.PageView;

/**
 * Platform Admin in-app notifications (arch 09 §5 {@code GET /admin/notifications}; FR-NTF-10, Product v5.0 §52.6):
 * the {@code ADMIN_*} catalogue codes, one row per admin ({@code notification.notification}, recipient_type ADMIN).
 * They are not the admin alerts of E7-56 ({@code GET /admin/alerts}). Sprint 7 contract (E7-98): stubs answering 501
 * until E7-99 implements them. Same shape as the customer and venue lists (E7-43, E7-55). Admin DTOs only.
 */
@RestController
@RequestMapping("/api/v1/admin/notifications")
@Tag(name = "admin-notifications")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Validated
public class AdminNotificationController {

    @GetMapping
    @Operation(operationId = "adminListNotifications", summary = "My admin notifications, newest first (FR-NTF-10)",
            description = "Cursor paging (arch 09 §1.2). Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<PageView<AdminNotification>> list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(100) Integer limit) {
        throw NotImplementedYet.stub();
    }

    @PostMapping("/{notificationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminMarkNotificationRead", summary = "Mark one notification as read",
            description = "Reading an already-read notification changes nothing (204). Implemented by E7-99.")
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    public void markRead(@PathVariable UUID notificationId) {
        throw NotImplementedYet.stub();
    }

    /** A {@code notification.notification} row for this admin. */
    @Schema(name = "AdminNotification")
    public record AdminNotification(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID id,
            @NotNull @Schema(description = "An ADMIN_* notification_catalogue code; the app owns the text (ADR-021).",
                    example = "ADMIN_EMERGENCY_DECLARED") String code,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) UUID bookingId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) UUID tournamentId,
            @NotNull @Schema(description = "Machine values for the text; never prose.") Map<String, Object> params,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "2026-12-02T15:05:00Z")
            Instant readAt,
            @NotNull @Schema(example = "2026-12-02T15:04:00Z") Instant createdAt) {
    }
}
