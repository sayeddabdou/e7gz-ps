package ps.e7gz.booking.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.booking.internal.AdminBookingRemediations;
import ps.e7gz.booking.internal.AdminBookingRemediations.Action;
import ps.e7gz.booking.internal.AdminBookings;
import ps.e7gz.booking.web.AdminBookingQueryController.AdminBookingDetail;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.ResponseMetaFactory;
import ps.e7gz.messaging.api.Idempotency;
import ps.e7gz.messaging.api.ResultAggregate;
import ps.e7gz.messaging.api.StoredResponse;

/**
 * Platform Admin booking remediation (arch 09 §5 {@code POST /admin/bookings/{id}/cancel} · {@code /terminate-active} ·
 * {@code /correct}; FRS §2.10 Platform Admin reserved actions, Product v5.0 §54.4). Sprint 7 contract (E7-98),
 * implemented by E7-99 on {@link AdminBookingRemediations}. Which reason each route writes is a PO decision of 2 Dec 2026 (E7-98):
 * the route decides it, the admin does not pick a code. Each needs a reason, is audited, and is in ADR-015's scope
 * (Idempotency-Key required). There is no admin booking-creation route (arch 09 §5).
 */
@RestController
@RequestMapping("/api/v1/admin/bookings/{bookingId}")
@Tag(name = "admin-bookings")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminBookingRemediationController {

    /** {@code technical.idempotency_record.endpoint} (arch 08 section 6). */
    private static final String BASE = "POST /api/v1/admin/bookings/{bookingId}/";

    private final AdminBookingRemediations remediations;
    private final AdminBookings bookings;
    private final Idempotency idempotency;
    private final ResponseMetaFactory meta;

    AdminBookingRemediationController(AdminBookingRemediations remediations, AdminBookings bookings,
                                      Idempotency idempotency,
                                      ResponseMetaFactory meta) {
        this.remediations = remediations;
        this.bookings = bookings;
        this.idempotency = idempotency;
        this.meta = meta;
    }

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
            @Valid @RequestBody AdminBookingReasonRequest request,
            @AuthenticationPrincipal AuthenticatedSubject admin) {
        return end(admin, bookingId, Action.CANCEL, "cancel", request.reason(), true, idempotencyKey, request);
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
            @Valid @RequestBody AdminBookingReasonRequest request,
            @AuthenticationPrincipal AuthenticatedSubject admin) {
        return end(admin, bookingId, Action.TERMINATE_ACTIVE, "terminate-active", request.reason(), true,
                idempotencyKey, request);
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
            @Valid @RequestBody AdminBookingCorrectRequest request,
            @AuthenticationPrincipal AuthenticatedSubject admin) {
        return end(admin, bookingId, Action.CORRECT, "correct", request.reason(), request.serviceFailure(),
                idempotencyKey, request);
    }

    private DataResponse<AdminBookingDetail> end(AuthenticatedSubject admin, UUID bookingId, Action action,
                                                 String route, String reason, boolean serviceFailure, UUID key,
                                                 Object request) {
        return meta.data(remediations.end(admin.id(), bookingId, action, reason, serviceFailure,
                idempotency.request(admin, BASE + route, key, Map.of("bookingId", bookingId), request),
                StoredResponse.of(AdminBookingDetail.class, 200,
                        (AdminBookingDetail b) -> new ResultAggregate("BOOKING", b.bookingId()))
                        .replayedThrough((context, stored) -> stored.customer() == null
                                || bookings.customerPhoneShown(context, stored.customer().userId())
                                ? stored : stored.withoutCustomerPhone()),
                AdminBookingDetail::of).body());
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
