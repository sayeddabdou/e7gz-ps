package ps.e7gz.booking.internal;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminBookingFigures;
import ps.e7gz.common.codes.BookingStatus;

/** {@link AdminBookingFigures} on {@code booking.booking} (E7-99). */
@Component
class JdbcAdminBookingFigures implements AdminBookingFigures {

    private final JdbcClient jdbc;

    JdbcAdminBookingFigures(DataSource appDataSource) {
        this.jdbc = JdbcClient.create(appDataSource);
    }

    @Override
    public Map<BookingStatus, Integer> ofBusinessDate(LocalDate businessDate) {
        Map<BookingStatus, Integer> counts = new EnumMap<>(BookingStatus.class);
        jdbc.sql("SELECT status, count(*) AS n FROM booking.booking WHERE business_date = :day GROUP BY status")
                .param("day", businessDate)
                .query(rs -> {
                    counts.put(BookingStatus.valueOf(rs.getString("status")), rs.getInt("n"));
                });
        return counts;
    }

    @Override
    public int pendingVenueRequests() {
        return jdbc.sql("SELECT count(*) FROM booking.booking WHERE status = 'PENDING'")
                .query(Integer.class).single();
    }

    @Override
    public Optional<Found> find(UUID bookingId) {
        return jdbc.sql("""
                        SELECT b.id, b.status, v.name, b.start_at
                          FROM booking.booking b JOIN venue.venue v ON v.id = b.venue_id
                         WHERE b.id = :id""")
                .param("id", bookingId)
                .query((rs, n) -> new Found(rs.getObject("id", UUID.class),
                        BookingStatus.valueOf(rs.getString("status")), rs.getString("name"),
                        rs.getObject("start_at", OffsetDateTime.class).toInstant()))
                .optional();
    }
}
