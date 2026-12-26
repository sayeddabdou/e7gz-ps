package ps.e7gz.admin.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminBookingFigures;
import ps.e7gz.admin.api.AdminOperationsFigures;
import ps.e7gz.admin.api.AdminReviewFigures;
import ps.e7gz.admin.api.AdminVenueFigures;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.persistence.DataSourceConfig;
import ps.e7gz.identity.api.CustomerDirectory;

/**
 * The Platform Admin Dashboard (FR-ADM-01; E7-99, PO decision 2 Dec 2026): today's figures and the open work, each count
 * read from the module that owns it. "Today" is the Africa/Cairo date of the server clock. Separate reads, not one
 * snapshot: the figures are a glance, and each links to its own list.
 */
@Component
public class AdminDashboards {

    static final ZoneId ZONE = ZoneId.of("Africa/Cairo");

    public record Dashboard(LocalDate businessDate, Map<BookingStatus, Integer> bookingsToday,
                            int pendingVenueRequests, int activeVenues, int newCustomersToday,
                            int unacknowledgedAlerts, int openReviewReports, int openDeletionRequests,
                            int activeEmergencies, int openOwnerReviews) {
    }

    private final Clock clock;
    private final JdbcClient jdbc;
    private final AdminBookingFigures bookings;
    private final AdminVenueFigures venues;
    private final AdminOperationsFigures operations;
    private final AdminReviewFigures reviews;
    private final CustomerDirectory customers;

    AdminDashboards(Clock clock, @Qualifier(DataSourceConfig.ADMIN_DATA_SOURCE) DataSource adminDataSource,
                    AdminBookingFigures bookings, AdminVenueFigures venues, AdminOperationsFigures operations,
                    AdminReviewFigures reviews, CustomerDirectory customers) {
        this.clock = clock;
        this.jdbc = JdbcClient.create(adminDataSource);
        this.bookings = bookings;
        this.venues = venues;
        this.operations = operations;
        this.reviews = reviews;
        this.customers = customers;
    }

    public Dashboard today() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZONE);
        Instant from = today.atStartOfDay(ZONE).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(ZONE).toInstant();
        int alerts = jdbc.sql("SELECT count(*) FROM admin.admin_alert WHERE acknowledged_at IS NULL")
                .query(Integer.class).single();
        return new Dashboard(today, bookings.ofBusinessDate(today), bookings.pendingVenueRequests(),
                venues.activeVenues(), customers.registeredBetween(from, to), alerts, reviews.openReports(),
                customers.openDeletionRequests(), operations.unresolvedEmergencies(), operations.openOwnerReviews());
    }
}
