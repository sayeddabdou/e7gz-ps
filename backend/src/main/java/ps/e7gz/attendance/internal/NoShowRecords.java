package ps.e7gz.attendance.internal;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.trust.api.NoShowPenalties;
import ps.e7gz.trust.api.TrustCustomers;

/**
 * The Platform Admin's No-show Records (FR-ADM-07, Product v5.0 section 51.7; E7-99): one row per recorded no-show, a
 * reversed one included (recorded evidence is never erased, FR-ATT-12), and a result an Admin corrected to
 * ABSENT_NO_SHOW (FR-ATT-13), which counts as one. The newest record first, then by booking id, keyset cursor paging
 * (arch 09 section 1.2). The names come from Trust's customer port and the penalty and Ban from {@link NoShowPenalties}.
 */
@Component
public class NoShowRecords {

    static final int DEFAULT_PAGE_SIZE = 20;

    static final String PAGE = """
            SELECT * FROM (
                SELECT b.id AS booking_id, b.customer_id, b.venue_id, v.name AS venue_name, b.resource_name_snapshot,
                       b.business_date, b.start_at, COALESCE(ar.no_show_at, ar.resolved_at) AS recorded_at,
                       ar.no_show_reversed_at IS NOT NULL AS reversed
                  FROM attendance.attendance_record ar
                  JOIN booking.booking b ON b.id = ar.booking_id
                  JOIN venue.venue v ON v.id = b.venue_id
                 WHERE (ar.no_show_at IS NOT NULL OR ar.result = 'ABSENT_NO_SHOW')
                   AND (CAST(:user AS uuid) IS NULL OR b.customer_id = CAST(:user AS uuid))
                   AND (CAST(:venue AS uuid) IS NULL OR b.venue_id = CAST(:venue AS uuid))
                   AND (CAST(:from AS date) IS NULL OR b.business_date >= CAST(:from AS date))
                   AND (CAST(:to AS date) IS NULL OR b.business_date <= CAST(:to AS date))) r
             WHERE CAST(:afterAt AS timestamptz) IS NULL
                OR (r.recorded_at, r.booking_id) < (CAST(:afterAt AS timestamptz), CAST(:afterId AS uuid))
             ORDER BY r.recorded_at DESC, r.booking_id DESC
             LIMIT :limit
            """;

    public record Row(UUID bookingId, UUID customerId, UUID venueId, String venueName, String resourceName,
                      LocalDate businessDate, Instant startAt, Instant recordedAt, boolean reversed) {
    }

    public record Item(Row row, String username, NoShowPenalties.Penalty penalty) {
    }

    public record Page(List<Item> items, String nextCursor) {
    }

    private record Position(Instant recordedAt, UUID bookingId) {
    }

    private final JdbcClient jdbc;
    private final TrustCustomers customers;
    private final NoShowPenalties penalties;

    NoShowRecords(DataSource appDataSource, TrustCustomers customers, NoShowPenalties penalties) {
        this.jdbc = JdbcClient.create(appDataSource);
        this.customers = customers;
        this.penalties = penalties;
    }

    /** {@code from} and {@code to} are business dates, inclusive; {@code to} before {@code from} is refused. */
    public Page list(UUID userId, UUID venueId, LocalDate from, LocalDate to, String cursor, Integer limit) {
        if (from != null && to != null && to.isBefore(from)) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "to");
        }
        Position after = decode(cursor);
        int size = limit == null ? DEFAULT_PAGE_SIZE : limit;
        List<Row> rows = jdbc.sql(PAGE)
                .param("user", userId).param("venue", venueId).param("from", from).param("to", to)
                .param("afterAt", after == null ? null : OffsetDateTime.ofInstant(after.recordedAt(), ZoneOffset.UTC))
                .param("afterId", after == null ? null : after.bookingId())
                .param("limit", size + 1)
                .query(NoShowRecords::row).list();
        boolean more = rows.size() > size;
        List<Row> page = more ? rows.subList(0, size) : rows;
        Map<UUID, TrustCustomers.Customer> names = customers.of(page.stream().map(Row::customerId).toList());
        Map<UUID, NoShowPenalties.Penalty> standing = penalties.of(page.stream()
                .collect(Collectors.toMap(Row::bookingId, Row::customerId)));
        List<Item> items = page.stream().map(row -> new Item(row, names.get(row.customerId()).username(),
                standing.getOrDefault(row.bookingId(), new NoShowPenalties.Penalty(0, 0, null, null)))).toList();
        return new Page(items, more ? encode(new Position(page.getLast().recordedAt(), page.getLast().bookingId()))
                : null);
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("booking_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("venue_id", UUID.class), rs.getString("venue_name"),
                rs.getString("resource_name_snapshot"), rs.getObject("business_date", LocalDate.class),
                rs.getObject("start_at", OffsetDateTime.class).toInstant(),
                rs.getObject("recorded_at", OffsetDateTime.class).toInstant(), rs.getBoolean("reversed"));
    }

    private static String encode(Position position) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (position.recordedAt() + "|" + position.bookingId()).getBytes(StandardCharsets.UTF_8));
    }

    /** Null or blank is the first page; anything else that is not a cursor is VALIDATION_FAILED on {@code cursor}. */
    private static Position decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
            if (parts.length != 2) {
                throw new IllegalArgumentException("not a cursor");
            }
            return new Position(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException | DateTimeParseException malformed) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "cursor");
        }
    }
}
