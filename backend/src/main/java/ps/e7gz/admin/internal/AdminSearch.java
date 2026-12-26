package ps.e7gz.admin.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminBookingFigures;
import ps.e7gz.admin.api.AdminVenueFigures;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.identity.api.CustomerDirectory;

/**
 * The Platform Admin Global Search (FR-ADM-01; E7-99, PO decision 2 Dec 2026): a booking by its exact Booking ID, users
 * by username, full name or phone, venues by name; at most {@link #GROUP_LIMIT} of each, best match first.
 */
@Component
public class AdminSearch {

    static final int GROUP_LIMIT = 5;
    static final int MIN_LENGTH = 2;

    public record Results(List<AdminBookingFigures.Found> bookings, List<CustomerDirectory.Found> users,
                          List<AdminVenueFigures.Found> venues) {
    }

    private final AdminBookingFigures bookings;
    private final CustomerDirectory customers;
    private final AdminVenueFigures venues;

    AdminSearch(AdminBookingFigures bookings, CustomerDirectory customers, AdminVenueFigures venues) {
        this.bookings = bookings;
        this.customers = customers;
        this.venues = venues;
    }

    public Results search(String q) {
        String text = q.strip();
        if (text.length() < MIN_LENGTH) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "q");
        }
        return new Results(bookingId(text).flatMap(bookings::find).stream().toList(),
                customers.search(text, GROUP_LIMIT), venues.search(text, GROUP_LIMIT));
    }

    /** {@code UUID.fromString} also accepts short groups; a Booking ID is exactly its canonical form. */
    private static Optional<UUID> bookingId(String text) {
        try {
            UUID id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }
}
