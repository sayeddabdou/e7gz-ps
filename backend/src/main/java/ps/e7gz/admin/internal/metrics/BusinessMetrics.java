package ps.e7gz.admin.internal.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;
import ps.e7gz.admin.internal.metrics.BusinessFigures.Figures;
import ps.e7gz.common.observability.LatestReport;
import ps.e7gz.common.observability.ReportGauges;
import ps.e7gz.common.observability.ReportGauges.Ratio;

/**
 * The PRD section 4.2 metrics of {@link BusinessFigures} as gauges (NFR-27, arch 11 section 5.2; E7-100): what the last
 * run of the metrics job counted, NaN until its first run and when it is no longer current ({@link LatestReport}).
 * Search-to-book conversion has no gauge of its own: it is
 * {@code e7gz.business.requests} over the counted venue detail views, divided in Prometheus.
 */
class BusinessMetrics {

    static final String PREFIX = "e7gz.business.";
    private static final int DAYS_PER_WEEK = 7;

    private final MeterRegistry registry;
    private final LatestReport<Figures> last;
    private final ReportGauges.PercentRows utilisation;
    private final ReportGauges.CountRows bans;
    private final ReportGauges.CountRows emergencies;

    BusinessMetrics(MeterRegistry registry, int windowDays, Duration refreshEvery) {
        this.registry = registry;
        this.last = new LatestReport<>(refreshEvery);
        count("requests", "Online booking requests", f -> f.requests().requests());
        ReportGauges.ratio(registry, PREFIX + "request.rate",
                "Online booking requests per week per active customer (one with a request in the window)", Tags.empty(),
                of(f -> new Ratio(f.requests().requests() * DAYS_PER_WEEK, f.requests().customers() * windowDays)));
        percent("confirmed.rate", "Requests that were ever CONFIRMED, percent",
                f -> new Ratio(f.requests().confirmed(), f.requests().requests()));
        ReportGauges.seconds(registry, PREFIX + "venue.response.median",
                "Median time from PENDING to the venue's accept or reject", Tags.empty(), median());
        percent("response.expiry.rate", "Requests that reached VENUE_RESPONSE_EXPIRED, percent",
                f -> new Ratio(f.requests().expired(), f.requests().requests()));
        percent("late.confirm.recovery.rate", "Expired requests revived to CONFIRMED, percent",
                f -> new Ratio(f.requests().revived(), f.requests().expired()));

        count("double.bookings", "Overlapping active reservations the nightly sweep found - target zero",
                f -> f.shares().doubleBookings());
        percent("manual.share", "Manual bookings of all bookings, percent",
                f -> new Ratio(f.shares().manual(), f.shares().bookings()));
        utilisation = new ReportGauges.PercentRows(registry, PREFIX + "utilisation",
                "Reserved of open resource time at one venue, percent");

        percent("no.show.rate", "ABSENT_NO_SHOW of the online bookings with an attendance result, percent",
                f -> new Ratio(f.attendance().noShows(), f.attendance().resolved()));
        bans = new ReportGauges.CountRows(registry, PREFIX + "bans", "Bans activated, by penalty stage");
        percent("admin.correction.rate", "Admin attendance and no-show corrections of attendance events, percent",
                f -> new Ratio(f.attendance().corrections(), f.attendance().events()));

        emergencies = new ReportGauges.CountRows(registry, PREFIX + "emergencies",
                "Emergencies declared at one venue, by type");
        count("owner.reviews", "Resources that entered OWNER_REVIEW_REQUIRED", f -> f.shares().ownerReviews());
        // A percentage by its arithmetic: interventions per 100 bookings (it can pass 100).
        percent("admin.interventions", "Audited Platform Admin actions per 100 bookings",
                f -> new Ratio(f.shares().interventions(), f.shares().bookings()));

        count("verified.players", "Customers who reached 10 completed attended bookings",
                f -> f.engagement().reachedTen());
        percent("verified.player.conversion", "Customers who reached 10 completed attended bookings, percent",
                f -> new Ratio(f.engagement().reachedTen(), f.engagement().customers()));
        percent("tournament.fill.rate", "Tournaments that passed their checkpoint of those created, percent",
                f -> new Ratio(f.engagement().filled(), f.engagement().tournaments()));
        percent("review.coverage", "ACTIVE venues with at least one ACTIVE review, percent",
                f -> new Ratio(f.engagement().reviewed(), f.engagement().venues()));
        count("review.reports.open", "Review reports not resolved yet", f -> f.shares().openReports());
        count("account.deletions.open", "Account Deletion requests not completed yet",
                f -> f.shares().openDeletions());
        percent("referral.conversion", "Referrals REWARDED of those created, percent",
                f -> new Ratio(f.engagement().rewarded(), f.engagement().referrals()));
    }

    void publish(Figures figures) {
        last.publish(figures);
        utilisation.replace(figures.utilisation(), last);
        bans.replace(figures.bans(), last);
        emergencies.replace(figures.emergencies(), last);
    }

    private void count(String name, String description, Function<Figures, Long> value) {
        ReportGauges.count(registry, PREFIX + name, description, Tags.empty(), of(value));
    }

    private void percent(String name, String description, Function<Figures, Ratio> value) {
        ReportGauges.percent(registry, PREFIX + name, description, Tags.empty(), of(value));
    }

    private Supplier<Duration> median() {
        return of(f -> f.requests().medianResponse());
    }

    private <T> Supplier<T> of(Function<Figures, T> value) {
        return () -> {
            Figures figures = last.get();
            return figures == null ? null : value.apply(figures);
        };
    }
}
