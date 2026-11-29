package ps.e7gz.attendance.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.attendance.internal.AttendanceReports;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.RateView;
import ps.e7gz.common.validation.ReportPeriod;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Platform Admin - the attendance mix and the check-in capture rate per venue (FR-AUD-12; PRD §4.2 G4; arch 01 §14 A5,
 * in launch scope by the PO decision of 26 Sep 2026). E7-104 (S7-E3); the route is E7-104's own (arch 09 §5 lists no
 * report route; D4-D7 of PO-DECISIONS-E7-104). Read-only. Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/reports")
@Tag(name = "admin-reports")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminAttendanceReportController {

    private final AttendanceReports reports;
    private final ResponseMetaFactory meta;

    public AdminAttendanceReportController(AttendanceReports reports, ResponseMetaFactory meta) {
        this.reports = reports;
        this.meta = meta;
    }

    @GetMapping("/attendance")
    @Operation(operationId = "adminGetAttendanceReport",
            summary = "Attendance mix and check-in capture rate per venue (FR-AUD-12)",
            description = "ONLINE bookings whose stored businessDate is in [from, to], both inclusive, at most 366 days "
                    + "(a Manual Booking has no attendance actions). The mix is the current attendance result over "
                    + "resolved records; the capture rate is ATTENDED ÷ bookings that reached ACTIVE (PRD §4.2). "
                    + "Venues with at least one online booking in range, by name. An unknown venueId gives an empty "
                    + "report.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<AdminAttendanceReport> attendance(
            @AuthenticationPrincipal AuthenticatedSubject admin,
            @Parameter(description = "First business date, inclusive.", example = "2027-01-01")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last business date, inclusive.", example = "2027-01-31")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "Only this venue.") @RequestParam(required = false) UUID venueId) {
        return meta.data(AdminAttendanceReport.of(reports.report(admin.id(), ReportPeriod.of(from, to), venueId)));
    }

    @Schema(name = "AdminAttendanceReport")
    public record AdminAttendanceReport(
            @NotNull @Schema(example = "2027-01-01") LocalDate from,
            @NotNull @Schema(example = "2027-01-31") LocalDate to,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The venue filter; null for every venue.") UUID venueId,
            @NotNull @Schema(description = "Every venue in the report together.") AttendanceFigures overall,
            @NotNull @Schema(description = "By venue name, then id.") List<VenueAttendance> venues) {

        static AdminAttendanceReport of(AttendanceReports.Report report) {
            return new AdminAttendanceReport(report.period().from(), report.period().to(), report.venueId(),
                    AttendanceFigures.of(report.overall()),
                    report.venues().stream()
                            .map(v -> new VenueAttendance(v.venueId(), v.venueName(), AttendanceFigures.of(v.figures())))
                            .toList());
        }
    }

    @Schema(name = "VenueAttendanceReport")
    public record VenueAttendance(@NotNull UUID venueId,
                                  @NotNull @Schema(example = "Level Up Nasr City") String venueName,
                                  @NotNull AttendanceFigures attendance) {
    }

    @Schema(name = "AttendanceReportFigures")
    public record AttendanceFigures(
            @NotNull @Schema(description = "The five results, always in this order; share ÷ resolved.")
            List<ResultCount> results,
            @NotNull @Schema(example = "8") Long resolved,
            @NotNull @Schema(description = "No result yet, or no attendance record yet.", example = "3") Long unresolved,
            @NotNull @Schema(description = "Online bookings that reached ACTIVE.", example = "8") Long reachedActive,
            @NotNull @Schema(description = "Of those, ATTENDED now.", example = "4") Long attendedOfReachedActive,
            @NotNull @Schema(description = "ATTENDED ÷ bookings that reached ACTIVE (PRD §4.2).")
            RateView checkInCaptureRate) {

        static AttendanceFigures of(AttendanceReports.Figures figures) {
            long resolved = figures.resolved();
            List<ResultCount> results = figures.results().entrySet().stream()
                    .map(e -> new ResultCount(e.getKey(), e.getValue(), RateView.of(e.getValue(), resolved)))
                    .toList();
            return new AttendanceFigures(results, resolved, figures.unresolved(), figures.reachedActive(),
                    figures.attendedOfReachedActive(),
                    RateView.of(figures.attendedOfReachedActive(), figures.reachedActive()));
        }
    }

    @Schema(name = "AttendanceResultCount")
    public record ResultCount(@NotNull AttendanceResult result, @NotNull @Schema(example = "4") Long count,
                              @NotNull @Schema(description = "÷ resolved records.") RateView share) {
    }
}
