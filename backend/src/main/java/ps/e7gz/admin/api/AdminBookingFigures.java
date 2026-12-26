package ps.e7gz.admin.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ps.e7gz.common.codes.BookingStatus;

/**
 * What the Platform Admin's Dashboard and Global Search read about bookings (FR-ADM-01; E7-99, PO decision 2 Dec 2026).
 * Declared here and implemented by Booking, which already depends on Admin (CLAUDE.md section 3: no module cycle).
 */
public interface AdminBookingFigures {

    /** Online and Manual Bookings of one stored {@code business_date} by status; a status without any is absent. */
    Map<BookingStatus, Integer> ofBusinessDate(LocalDate businessDate);

    /** Bookings PENDING right now, whatever their date. */
    int pendingVenueRequests();

    Optional<Found> find(UUID bookingId);

    record Found(UUID bookingId, BookingStatus status, String venueName, Instant startAt) {
    }
}
