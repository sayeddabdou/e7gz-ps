package ps.e7gz.booking.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.booking.internal.TerminalReasonCause;
import ps.e7gz.booking.internal.TerminalReasonGroup;
import ps.e7gz.booking.internal.TerminalReasonReports;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.RateView;
import ps.e7gz.common.validation.ReportPeriod;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Platform Admin - the terminal-reason distribution (FR-AUD-11; PRD §4.2 G3; arch 01 §14 A5, in launch scope by the PO
 * decision of 26 Sep 2026). E7-104 (S7-E3); the route is E7-104's own (arch 09 §5 lists no report route; D1-D3 of
 * PO-DECISIONS-E7-104). Read-only. Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/reports")
@Tag(name = "admin-reports")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminBookingReportController {

    private final TerminalReasonReports reports;
    private final ResponseMetaFactory meta;

    public AdminBookingReportController(TerminalReasonReports reports, ResponseMetaFactory meta) {
        this.reports = reports;
        this.meta = meta;
    }

    @GetMapping("/terminal-reasons")
    @Operation(operationId = "adminGetTerminalReasonReport",
            summary = "Why bookings end: the terminal-reason distribution (FR-AUD-11)",
            description = "Terminal bookings - COMPLETED, NO_SHOW, REJECTED, CANCELLED, online and manual - whose stored "
                    + "businessDate is in [from, to], both inclusive, at most 366 days. Every reason is listed with its "
                    + "v5.0 §33.2 group and its cause (CUSTOMER, VENUE, OPERATIONAL, PLATFORM); every share is over all "
                    + "terminal bookings (PRD §4.2). An unknown venueId gives an empty report.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<AdminTerminalReasonReport> terminalReasons(
            @AuthenticationPrincipal AuthenticatedSubject admin,
            @Parameter(description = "First business date, inclusive.", example = "2027-01-01")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last business date, inclusive.", example = "2027-01-31")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "Only this venue's bookings.") @RequestParam(required = false) UUID venueId) {
        TerminalReasonReports.Report report = reports.report(admin.id(), ReportPeriod.of(from, to), venueId);
        return meta.data(AdminTerminalReasonReport.of(report));
    }

    @Schema(name = "AdminTerminalReasonReport")
    public record AdminTerminalReasonReport(
            @NotNull @Schema(example = "2027-01-01") LocalDate from,
            @NotNull @Schema(example = "2027-01-31") LocalDate to,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The venue filter; null for every venue.") UUID venueId,
            @NotNull @Schema(description = "COMPLETED + NO_SHOW + REJECTED + CANCELLED.", example = "15")
            Long terminalBookings,
            @NotNull @Schema(example = "6") Long completed,
            @NotNull @Schema(example = "1") Long noShow,
            @NotNull @Schema(description = "REJECTED and CANCELLED, each with its reason.", example = "8") Long reasoned,
            @NotNull @Schema(description = "REJECTED or CANCELLED without a reason - target zero (PRD §4.2).",
                    example = "0") Long unreasoned,
            @NotNull @Schema(description = "OPERATIONAL + PLATFORM ÷ all terminal bookings (PRD §4.2).")
            RateView operationallyCausedRate,
            @NotNull @Schema(description = "The four causes, always in this order.") List<CauseCount> causes,
            @NotNull @Schema(description = "Every reason, zero or not, in the reason enum's order.")
            List<ReasonCount> reasons) {

        static AdminTerminalReasonReport of(TerminalReasonReports.Report report) {
            long terminal = report.terminal();
            List<CauseCount> causes = Arrays.stream(TerminalReasonCause.values())
                    .map(cause -> new CauseCount(cause, report.count(cause),
                            RateView.of(report.count(cause), terminal)))
                    .toList();
            List<ReasonCount> reasons = Arrays.stream(BookingTerminalReason.values())
                    .map(reason -> {
                        TerminalReasonGroup group = TerminalReasonGroup.of(reason);
                        long count = report.byReason().get(reason);
                        return new ReasonCount(reason, group, group.cause(), count, RateView.of(count, terminal));
                    })
                    .toList();
            return new AdminTerminalReasonReport(report.period().from(), report.period().to(), report.venueId(),
                    terminal, report.completed(), report.noShow(), report.reasoned(), report.unreasoned(),
                    RateView.of(report.operationallyCaused(), terminal), causes, reasons);
        }
    }

    @Schema(name = "TerminalReasonCauseCount")
    public record CauseCount(@NotNull TerminalReasonCause cause, @NotNull @Schema(example = "2") Long count,
                             @NotNull @Schema(description = "÷ all terminal bookings.") RateView share) {
    }

    @Schema(name = "TerminalReasonCount")
    public record ReasonCount(@NotNull BookingTerminalReason reason,
                              @NotNull @Schema(description = "v5.0 §33.2.") TerminalReasonGroup group,
                              @NotNull TerminalReasonCause cause,
                              @NotNull @Schema(example = "2") Long count,
                              @NotNull @Schema(description = "÷ all terminal bookings.") RateView share) {
    }
}
