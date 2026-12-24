package ps.e7gz.booking.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.booking.internal.AdminBookings;
import ps.e7gz.booking.internal.BookingHistoryEntry;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.codes.BookingEventDetailCode;
import ps.e7gz.common.codes.BookingEventType;
import ps.e7gz.common.codes.BookingHistoryEntryKind;
import ps.e7gz.common.codes.BookingSource;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.codes.ConsoleType;
import ps.e7gz.common.codes.FeeTreatment;
import ps.e7gz.common.codes.PlayMode;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.MoneyView;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.PageView;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Platform Admin Global Bookings (arch 09 §5 {@code GET /admin/bookings?…} · {@code /{id}}; FR-ADM-06, Product v5.0
 * §51.6). Sprint 7 contract (E7-98), implemented by E7-99 on {@link AdminBookings}. The admin remediation writes
 * are {@code AdminBookingRemediationController}; the attendance remediation is {@code AdminAttendanceController}
 * (E7-70). Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/bookings")
@Tag(name = "admin-bookings")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Validated
public class AdminBookingQueryController {

    private final AdminBookings bookings;
    private final ResponseMetaFactory meta;

    AdminBookingQueryController(AdminBookings bookings, ResponseMetaFactory meta) {
        this.bookings = bookings;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "adminListBookings",
            summary = "Bookings of every venue, filtered and searched (FR-ADM-06)",
            description = "Filters: business-date range (inclusive), area, venue, activity, status, source. q searches "
                    + "the Booking ID, the customer's username, full name or phone, and the venue name. Every "
                    + "parameter is optional. Newest startAt first; cursor paging (arch 09 §1.2). Implemented by "
                    + "E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<PageView<AdminBookingSummary>> list(
            @AuthenticationPrincipal AuthenticatedSubject admin,
            @Parameter(description = "First business date, inclusive.")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last business date, inclusive.")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID areaId,
            @RequestParam(required = false) UUID venueId,
            @RequestParam(required = false) Activity activity,
            @RequestParam(required = false) BookingStatus status,
            @RequestParam(required = false) BookingSource source,
            @Parameter(description = "Booking ID, username, full name, phone or venue name.")
            @RequestParam(required = false) @Size(min = 2, max = 100) String q,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(100) Integer limit) {
        AdminBookings.Page page = bookings.list(admin.id(),
                new AdminBookings.Filter(from, to, areaId, venueId, activity, status, source, q), cursor, limit);
        return meta.data(new PageView<>(page.items().stream().map(AdminBookingSummary::of).toList(),
                page.nextCursor()));
    }

    @GetMapping("/{bookingId}")
    @Operation(operationId = "adminGetBooking",
            summary = "One booking with its full lifecycle history (FR-ADM-06)",
            description = "Any booking, any state, any source. The history lists every status transition and every "
                    + "booking event in order (Product v5.0 §51.6, §33.2). Implemented by E7-99.")
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    public DataResponse<AdminBookingDetail> get(@AuthenticationPrincipal AuthenticatedSubject admin,
                                                @PathVariable UUID bookingId) {
        return meta.data(AdminBookingDetail.of(bookings.detail(admin.id(), bookingId)));
    }

    @Schema(name = "AdminBookingSummary")
    public record AdminBookingSummary(
            @NotNull UUID bookingId,
            @NotNull BookingStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingTerminalReason terminalReason,
            @NotNull BookingSource source,
            @NotNull UUID venueId,
            @NotNull @Schema(example = "Level Up Nasr City") String venueName,
            @NotNull @Schema(example = "Nasr City") String areaName,
            @NotNull Activity activity,
            @NotNull @Schema(example = "Room 3") String resourceName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The customer of an online booking; null for a manual one.") UUID userId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "omar_k") String username,
            @NotNull @Schema(example = "2026-12-02") LocalDate businessDate,
            @NotNull Instant startAt,
            @NotNull Instant endAt,
            @NotNull @Valid MoneyView total) {

        static AdminBookingSummary of(AdminBookings.Row b) {
            return new AdminBookingSummary(b.bookingId(), b.status(), b.terminalReason(), b.source(), b.venueId(),
                    b.venueName(), b.areaName(), b.activity(), b.resourceName(), b.customerId(), b.username(),
                    b.businessDate(), b.startAt(), b.endAt(), MoneyView.of(b.total()));
        }
    }

    @Schema(name = "AdminBookingDetail")
    public record AdminBookingDetail(
            @NotNull UUID bookingId,
            @NotNull BookingStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingTerminalReason terminalReason,
            @NotNull BookingSource source,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "null until the attendance is resolved (FR-ATT-07).")
            AttendanceResult attendanceResult,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The customer of an online booking; null for a manual one.")
            @Valid AdminBookingCustomer customer,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The walk-in of a manual booking; null for an online one.")
            @Valid AdminBookingWalkIn walkIn,
            @NotNull UUID venueId,
            @NotNull @Schema(example = "Level Up Nasr City") String venueName,
            @NotNull @Schema(example = "Nasr City") String areaName,
            @NotNull @Valid AdminBookingResource resource,
            @NotNull @Schema(example = "2026-12-02") LocalDate businessDate,
            @NotNull Instant startAt,
            @NotNull Instant endAt,
            @NotNull @Schema(example = "120") Integer durationMinutes,
            @NotNull @Valid MoneyView venuePrice,
            @NotNull @Schema(description = "The Booking Fee as it was when booked (historical).")
            @Valid MoneyView bookingFee,
            @NotNull @Valid MoneyView total,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "Set once the booking ends with a reason. For ADMIN_CORRECTION the fee is "
                            + "refunded only when a service failure was established (FRS §2.6).") FeeTreatment feeTreatment,
            @NotNull Instant createdAt,
            @NotNull List<@Valid AdminBookingHistoryEntry> history) {

        /** Arch 10 section 5.1, on an idempotent replay: the phone of an account anonymised since is left out. */
        AdminBookingDetail withoutCustomerPhone() {
            return new AdminBookingDetail(bookingId, status, terminalReason, source, attendanceResult,
                    customer.withoutPhone(), walkIn, venueId, venueName, areaName, resource, businessDate, startAt,
                    endAt, durationMinutes, venuePrice, bookingFee, total, feeTreatment, createdAt, history);
        }

        static AdminBookingDetail of(AdminBookings.Detail detail) {
            AdminBookings.Row b = detail.booking();
            boolean online = b.source() == BookingSource.ONLINE;
            return new AdminBookingDetail(b.bookingId(), b.status(), b.terminalReason(), b.source(),
                    detail.attendanceResult(),
                    online ? new AdminBookingCustomer(b.customerId(), b.username(), b.fullName(), b.phone()) : null,
                    online ? null : new AdminBookingWalkIn(b.walkInName(), b.walkInPhone()),
                    b.venueId(), b.venueName(), b.areaName(),
                    new AdminBookingResource(b.resourceId(), b.resourceName(), b.activity(), b.consoleType(),
                            b.playMode()),
                    b.businessDate(), b.startAt(), b.endAt(), b.durationMinutes(), MoneyView.of(b.venuePrice()),
                    MoneyView.of(b.bookingFee()), MoneyView.of(b.total()), b.feeTreatment(), b.createdAt(),
                    detail.history().stream().map(AdminBookingHistoryEntry::of).toList());
        }
    }

    @Schema(name = "AdminBookingCustomer")
    public record AdminBookingCustomer(
            @NotNull UUID userId,
            @NotNull @Schema(example = "omar_k") String username,
            @NotNull @Schema(example = "Omar Khaled") String fullName,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Schema(example = "+201001234567", description = "Absent for an anonymised account (FR-ACC-10).")
            String phone) {

        AdminBookingCustomer withoutPhone() {
            return new AdminBookingCustomer(userId, username, fullName, null);
        }
    }

    @Schema(name = "AdminBookingWalkIn")
    public record AdminBookingWalkIn(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "Karim") String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "+201112223334")
            String phone) {
    }

    @Schema(name = "AdminBookingResource")
    public record AdminBookingResource(
            @NotNull UUID id,
            @NotNull @Schema(example = "Room 3") String name,
            @NotNull Activity activity,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) ConsoleType consoleType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) PlayMode playMode) {
    }

    /** One status transition or one booking event, in order. */
    @Schema(name = "AdminBookingHistoryEntry")
    public record AdminBookingHistoryEntry(
            @NotNull Instant at,
            @NotNull BookingHistoryEntryKind kind,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingStatus fromStatus,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingStatus toStatus,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingTerminalReason terminalReason,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingEventType eventType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) BookingEventDetailCode detailCode) {

        static AdminBookingHistoryEntry of(AdminBookings.HistoryEntry row) {
            BookingHistoryEntry h = row.entry();
            return new AdminBookingHistoryEntry(h.at(), h.kind(), h.fromStatus(), h.toStatus(), h.terminalReason(),
                    h.eventType(), row.detailCode());
        }
    }
}
