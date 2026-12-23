package ps.e7gz.booking.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.booking.web.AdminBookingQueryController.AdminBookingDetail;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.NotImplementedYet;
import ps.e7gz.common.web.OpenApiConfig;

/**
 * Platform Admin booking remediation (arch 09 §5 {@code POST /admin/bookings/{id}/cancel} · {@code /terminate-active} ·
 * {@code /correct}; FRS §2.10 Platform Admin reserved actions, Product v5.0 §54.4). Sprint 7 contract (E7-98): stubs
 * answering 501 until E7-99 implements them. Which reason each route writes is a PO decision of 2 Dec 2026 (E7-98):
 * the route decides it, the admin does not pick a code. Each needs a reason, is audited, and is in ADR-015's scope
 * (Idempotency-Key required). There is no admin booking-creation route (arch 09 §5).
 */
@RestController
@RequestMapping("/api/v1/admin/bookings/{bookingId}")
@Tag(name = "admin-bookings")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminBookingRemediationController {

    @PostMapping("/cancel")
    @Operation(operationId = "adminCancelBooking",
            summary = "Cancel a non-terminal booking: CANCELLED ADMIN_CANCELLED (FRS §2.1, §2.6)",
            description = "PENDING, VENUE_RESPONSE_EXPIRED, AWAITING_CUSTOMER_CONFIRMATION or CONFIRMED; an ACTIVE "
                    + "booking uses terminate-active. The customer is not at fault: fee treatment FULL. Releases the "
                    + "room or hold and the commitment. Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    @ApiError(status = 409, codes = ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED)
    @ApiError(status = 422, codes = ApiErrorCode.IDEMPOTENCY_KEY_REUSED)
    public DataResponse<AdminBookingDetail> cancel(
            @RequestHeader(OpenApiConfig.IDEMPOTENCY_KEY) UUID idempotencyKey,
            @PathVariable UUID bookingId,
            @Valid @RequestBody AdminBookingReasonRequest request) {
        throw NotImplementedYet.stub();
    }

    @PostMapping("/terminate-active")
    @Operation(operationId = "adminTerminateActiveBooking",
            summary = "End an ACTIVE booking early: CANCELLED ADMIN_CANCELLED (FRS §2.1)",
            description = "ACTIVE only. Releases the remaining interval; the attendance result comes from the "
                    + "evidence recorded so far. Fee treatment FULL. Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    @ApiError(status = 409, codes = ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED)
    @ApiError(status = 422, codes = ApiErrorCode.IDEMPOTENCY_KEY_REUSED)
    public DataResponse<AdminBookingDetail> terminateActive(
            @RequestHeader(OpenApiConfig.IDEMPOTENCY_KEY) UUID idempotencyKey,
            @PathVariable UUID bookingId,
            @Valid @RequestBody AdminBookingReasonRequest request) {
        throw NotImplementedYet.stub();
    }

    @PostMapping("/correct")
    @Operation(operationId = "adminCorrectBooking",
            summary = "Correct a non-terminal booking: CANCELLED ADMIN_CORRECTION (FRS §2.6)",
            description = "Any non-terminal booking, ACTIVE included. The Booking Fee is refunded only when "
                    + "serviceFailure is true (FRS §2.6: refund only when a service failure is established). "
                    + "Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    @ApiError(status = 409, codes = ApiErrorCode.ADMIN_ACTION_NOT_ALLOWED)
    @ApiError(status = 422, codes = ApiErrorCode.IDEMPOTENCY_KEY_REUSED)
    public DataResponse<AdminBookingDetail> correct(
            @RequestHeader(OpenApiConfig.IDEMPOTENCY_KEY) UUID idempotencyKey,
            @PathVariable UUID bookingId,
            @Valid @RequestBody AdminBookingCorrectRequest request) {
        throw NotImplementedYet.stub();
    }

    @Schema(name = "AdminBookingReasonRequest")
    public record AdminBookingReasonRequest(
            @NotBlank @Size(max = 500) @Schema(example = "Venue confirmed a double sale by phone") String reason) {
    }

    @Schema(name = "AdminBookingCorrectRequest")
    public record AdminBookingCorrectRequest(
            @NotBlank @Size(max = 500) @Schema(example = "Room was unusable on arrival") String reason,
            @NotNull @Schema(description = "A service failure is established: the Booking Fee is refunded.")
            Boolean serviceFailure) {
    }
}
