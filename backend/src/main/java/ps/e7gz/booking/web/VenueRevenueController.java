package ps.e7gz.booking.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.booking.api.VenueRevenue;
import ps.e7gz.booking.internal.VenueRevenues;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.MoneyView;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.validation.ReportPeriod;
import ps.e7gz.common.web.ResponseMetaFactory;

/**
 * Venue Dashboard Revenue page (arch 09 §4.1 {@code GET /venue/revenue}; FR-VEN-36, FR-AUD-08), the E7-39 review
 * carry-forward built in E7-104 (PO decision 6 Oct 2026; D10 of PO-DECISIONS-E7-104) on the Overview's revenue read
 * ({@link VenueRevenue}), for the signed-in account's own venue. The Dashboard is not a POS or accounting system: no
 * payment method, no cash/card split, no reconciliation field.
 */
@RestController
@RequestMapping("/api/v1/venue")
@Tag(name = "venue-overview")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class VenueRevenueController {

    static final String ACTIVITY_BREAKDOWN = "activity";

    private final VenueRevenues revenues;
    private final ResponseMetaFactory meta;

    public VenueRevenueController(VenueRevenues revenues, ResponseMetaFactory meta) {
        this.revenues = revenues;
        this.meta = meta;
    }

    @GetMapping("/revenue")
    @Operation(operationId = "venueGetRevenue",
            summary = "Online, manual and tournament revenue over business dates (FR-VEN-36)",
            description = "COMPLETED bookings (their venue price, never the Booking Fee) and COMPLETED tournaments "
                    + "(their stored venue cost) whose stored businessDate is in [from, to], both inclusive, at most "
                    + "366 days (PO decision 6 Oct 2026; FR-TRN-30). With breakdown=activity, byActivity lists each "
                    + "activity that has revenue in range. No payment method, cash/card split or reconciliation "
                    + "field. Every number comes from here: the Dashboard sums nothing.")
    @ApiError(status = 400, codes = ApiErrorCode.VALIDATION_FAILED)
    public DataResponse<VenueRevenueReport> revenue(
            @AuthenticationPrincipal AuthenticatedSubject venue,
            @Parameter(description = "First business date, inclusive.", example = "2027-01-01")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last business date, inclusive.", example = "2027-01-31")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "activity: add the per-activity breakdown.",
                    schema = @Schema(allowableValues = ACTIVITY_BREAKDOWN))
            @RequestParam(required = false) String breakdown) {
        if (breakdown != null && !ACTIVITY_BREAKDOWN.equals(breakdown)) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "breakdown");
        }
        ReportPeriod period = ReportPeriod.of(from, to);
        return meta.data(VenueRevenueReport.of(period, revenues.of(venue.id(), period), breakdown != null));
    }

    @Schema(name = "VenueRevenueReport")
    public record VenueRevenueReport(
            @NotNull @Schema(example = "2027-01-01") LocalDate from,
            @NotNull @Schema(example = "2027-01-31") LocalDate to,
            @NotNull @Schema(description = "online + manual + tournament.") MoneyView total,
            @NotNull @Schema(description = "COMPLETED online bookings.") MoneyView online,
            @NotNull @Schema(description = "COMPLETED manual bookings.") MoneyView manual,
            @NotNull @Schema(description = "COMPLETED tournaments.") MoneyView tournament,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "With breakdown=activity only: each activity with revenue in range, in the order "
                            + "PLAYSTATION, BILLIARDS, PING_PONG; null without it.") List<ActivityRevenue> byActivity) {

        static VenueRevenueReport of(ReportPeriod period, VenueRevenue.Breakdown breakdown, boolean byActivity) {
            VenueRevenue.Figures total = breakdown.total();
            List<ActivityRevenue> rows = !byActivity ? null : breakdown.byActivity().entrySet().stream()
                    .map(e -> ActivityRevenue.of(e.getKey(), e.getValue()))
                    .toList();
            return new VenueRevenueReport(period.from(), period.to(), MoneyView.of(total.total()),
                    MoneyView.of(total.online()), MoneyView.of(total.manual()), MoneyView.of(total.tournament()),
                    rows);
        }
    }

    @Schema(name = "VenueActivityRevenue")
    public record ActivityRevenue(@NotNull Activity activity, @NotNull MoneyView total, @NotNull MoneyView online,
                                  @NotNull MoneyView manual, @NotNull MoneyView tournament) {

        static ActivityRevenue of(Activity activity, VenueRevenue.Figures figures) {
            return new ActivityRevenue(activity, MoneyView.of(figures.total()), MoneyView.of(figures.online()),
                    MoneyView.of(figures.manual()), MoneyView.of(figures.tournament()));
        }
    }
}
