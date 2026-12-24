package ps.e7gz.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.admin.internal.AdminDashboards;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Platform Admin Dashboard (arch 09 §5 {@code GET /admin/dashboard}; FR-ADM-01). Sprint 7 contract (E7-98), implemented
 * by E7-99 on {@link AdminDashboards}. What it carries is a PO decision of 2 Dec 2026 (E7-98): today's booking figures
 * and the open work, each count linking to its own module. Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/dashboard")
@Tag(name = "admin-dashboard")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminDashboardController {

    private final AdminDashboards dashboards;
    private final ResponseMetaFactory meta;

    AdminDashboardController(AdminDashboards dashboards, ResponseMetaFactory meta) {
        this.dashboards = dashboards;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "adminGetDashboard",
            summary = "Today's booking figures and the open work (FR-ADM-01; PO decision 2 Dec 2026)",
            description = "Counts only; each links to its module. 'Today' is the current business date in "
                    + "Africa/Cairo. Implemented by E7-99.")
    public DataResponse<AdminDashboard> get() {
        return meta.data(AdminDashboard.of(dashboards.today()));
    }

    @Schema(name = "AdminDashboard")
    public record AdminDashboard(
            @NotNull @Schema(description = "The business date the 'today' figures are for (Africa/Cairo).",
                    example = "2026-12-02") LocalDate businessDate,
            @NotNull @Schema(description = "Online and manual bookings of today's business date, one row per status "
                    + "that has any.") List<@Valid AdminDashboardStatusCount> bookingsToday,
            @NotNull @Schema(description = "PENDING bookings waiting for a venue's answer right now.", example = "4")
            Integer pendingVenueRequests,
            @NotNull @Schema(description = "Venues with Marketplace Status ACTIVE.", example = "15")
            Integer activeVenues,
            @NotNull @Schema(description = "Customers who registered on today's business date.", example = "23")
            Integer newCustomersToday,
            @NotNull @Valid AdminDashboardOpenWork openWork) {

        static AdminDashboard of(AdminDashboards.Dashboard d) {
            return new AdminDashboard(d.businessDate(),
                    d.bookingsToday().entrySet().stream()
                            .map(e -> new AdminDashboardStatusCount(e.getKey(), e.getValue())).toList(),
                    d.pendingVenueRequests(), d.activeVenues(), d.newCustomersToday(),
                    new AdminDashboardOpenWork(d.unacknowledgedAlerts(), d.openReviewReports(),
                            d.openDeletionRequests(), d.activeEmergencies(), d.openOwnerReviews()));
        }
    }

    @Schema(name = "AdminDashboardStatusCount")
    public record AdminDashboardStatusCount(
            @NotNull BookingStatus status,
            @NotNull @Schema(example = "12") Integer count) {
    }

    /** What waits for an admin: each count opens its own list. */
    @Schema(name = "AdminDashboardOpenWork")
    public record AdminDashboardOpenWork(
            @NotNull @Schema(description = "GET /admin/alerts?acknowledged=false", example = "2")
            Integer unacknowledgedAlerts,
            @NotNull @Schema(description = "GET /admin/review-reports, unresolved", example = "1")
            Integer openReviewReports,
            @NotNull @Schema(description = "GET /admin/users/account-deletion-requests?completed=false",
                    example = "0") Integer openDeletionRequests,
            @NotNull @Schema(description = "GET /admin/emergencies, not ENDED or CONVERTED", example = "0")
            Integer activeEmergencies,
            @NotNull @Schema(description = "GET /admin/owner-reviews?resolved=false", example = "0")
            Integer openOwnerReviews) {
    }
}
