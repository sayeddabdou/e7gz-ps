package ps.e7gz.trust.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.common.codes.BanConsequenceType;
import ps.e7gz.common.codes.BanInstanceStatus;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.NotImplementedYet;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.PageView;

/**
 * Platform Admin No-show Records (arch 09 §5 {@code GET /admin/no-shows}; FR-ADM-07, Product v5.0 §51.7). Sprint 7
 * contract (E7-98): a stub answering 501 until E7-99 implements it. Reversing a no-show stays on the attendance routes
 * (E7-70). Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/no-shows")
@Tag(name = "admin-no-shows")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Validated
public class AdminNoShowController {

    @GetMapping
    @Operation(operationId = "adminListNoShows",
            summary = "No-show records with their penalty and ban, newest first (FR-ADM-07)",
            description = "One row per recorded no-show, reversed ones included (reversed = true). Every filter is "
                    + "optional; from and to are business dates, inclusive. Cursor paging (arch 09 §1.2). "
                    + "Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<PageView<AdminNoShowRecord>> list(
            @Parameter(description = "Only this customer's no-shows.") @RequestParam(required = false) UUID userId,
            @Parameter(description = "Only this venue's no-shows.") @RequestParam(required = false) UUID venueId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(100) Integer limit) {
        throw NotImplementedYet.stub();
    }

    @Schema(name = "AdminNoShowRecord")
    public record AdminNoShowRecord(
            @NotNull UUID bookingId,
            @NotNull UUID userId,
            @NotNull @Schema(example = "omar_k") String username,
            @NotNull UUID venueId,
            @NotNull @Schema(example = "Level Up Nasr City") String venueName,
            @NotNull @Schema(example = "Room 3") String resourceName,
            @NotNull @Schema(example = "2026-12-01") LocalDate businessDate,
            @NotNull Instant startAt,
            @NotNull @Schema(description = "When the venue recorded the no-show.") Instant recordedAt,
            @NotNull @Schema(description = "Reversed by a Platform Admin (FR-ATT-12).") Boolean reversed,
            @NotNull @Schema(description = "The customer's consecutive no-show count after this one.", example = "2")
            Integer consecutiveCount,
            @NotNull @Schema(description = "The penalty stage after this one (FR-TRS-13).", example = "0")
            Integer penaltyStage,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "What this no-show caused: a new ban (CREATE) or a longer one (EXTEND); null when "
                            + "it caused no ban.") BanConsequenceType penaltyResult,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The ban it caused; null when none.") @Valid AdminNoShowBan ban) {
    }

    @Schema(name = "AdminNoShowBan")
    public record AdminNoShowBan(
            @NotNull UUID banId,
            @NotNull BanInstanceStatus status,
            @NotNull Instant activatedAt,
            @NotNull Instant endsAt) {
    }
}
