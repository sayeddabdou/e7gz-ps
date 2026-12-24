package ps.e7gz.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.admin.api.AdminBookingFigures;
import ps.e7gz.admin.api.AdminVenueFigures;
import ps.e7gz.admin.internal.AdminSearch;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.codes.MarketplaceStatus;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.ResponseMetaFactory;
import ps.e7gz.identity.api.CustomerDirectory;

/**
 * Platform Admin Global Search (arch 09 §5 {@code GET /admin/search?q=}; FR-ADM-01). Sprint 7 contract (E7-98),
 * implemented by E7-99 on {@link AdminSearch}. What it searches is a PO decision of 2 Dec 2026 (E7-98): bookings, users
 * and venues, grouped, up to 5 of each; each result opens its own module. Admin DTOs only (arch 09 §1.1).
 */
@RestController
@RequestMapping("/api/v1/admin/search")
@Tag(name = "admin-search")
@SecurityRequirement(name = OpenApiConfig.BEARER)
@Validated
public class AdminSearchController {

    private final AdminSearch search;
    private final ResponseMetaFactory meta;

    AdminSearchController(AdminSearch search, ResponseMetaFactory meta) {
        this.search = search;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "adminSearch",
            summary = "Find a booking, a user or a venue from one box (FR-ADM-01; PO decision 2 Dec 2026)",
            description = "A booking by its exact Booking ID; users by username, full name or phone; venues by name. "
                    + "Up to 5 of each, best match first; an empty group is an empty list. Implemented by E7-99.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<AdminSearchResults> search(
            @Parameter(description = "At least 2 characters.") @RequestParam @NotBlank @Size(min = 2, max = 100)
            String q) {
        return meta.data(AdminSearchResults.of(search.search(q)));
    }

    @Schema(name = "AdminSearchResults")
    public record AdminSearchResults(
            @NotNull List<@Valid AdminSearchBooking> bookings,
            @NotNull List<@Valid AdminSearchUser> users,
            @NotNull List<@Valid AdminSearchVenue> venues) {

        static AdminSearchResults of(AdminSearch.Results found) {
            return new AdminSearchResults(found.bookings().stream().map(AdminSearchBooking::of).toList(),
                    found.users().stream().map(AdminSearchUser::of).toList(),
                    found.venues().stream().map(AdminSearchVenue::of).toList());
        }
    }

    @Schema(name = "AdminSearchBooking", description = "Opens GET /admin/bookings/{bookingId}.")
    public record AdminSearchBooking(
            @NotNull UUID bookingId,
            @NotNull BookingStatus status,
            @NotNull @Schema(example = "Level Up Nasr City") String venueName,
            @NotNull Instant startAt) {

        static AdminSearchBooking of(AdminBookingFigures.Found b) {
            return new AdminSearchBooking(b.bookingId(), b.status(), b.venueName(), b.startAt());
        }
    }

    @Schema(name = "AdminSearchUser", description = "Opens GET /admin/users/{userId}.")
    public record AdminSearchUser(
            @NotNull UUID userId,
            @NotNull @Schema(example = "omar_k") String username,
            @NotNull @Schema(example = "Omar Khaled") String fullName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "+201001234567",
                    description = "null for an anonymised account (FR-ACC-10).") String phone) {

        static AdminSearchUser of(CustomerDirectory.Found u) {
            return new AdminSearchUser(u.userId(), u.username(), u.fullName(), u.phone());
        }
    }

    @Schema(name = "AdminSearchVenue", description = "Opens GET /admin/venues/{venueId}.")
    public record AdminSearchVenue(
            @NotNull UUID venueId,
            @NotNull @Schema(example = "Level Up Nasr City") String name,
            @NotNull @Schema(example = "Nasr City") String areaName,
            @NotNull MarketplaceStatus marketplaceStatus) {

        static AdminSearchVenue of(AdminVenueFigures.Found v) {
            return new AdminSearchVenue(v.venueId(), v.name(), v.areaName(), v.marketplaceStatus());
        }
    }
}
