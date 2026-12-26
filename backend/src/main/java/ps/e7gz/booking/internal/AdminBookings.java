package ps.e7gz.booking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import ps.e7gz.booking.api.AttendanceEvidence;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.AttendanceResult;
import ps.e7gz.common.codes.BookingEventDetailCode;
import ps.e7gz.common.codes.BookingSource;
import ps.e7gz.common.codes.BookingStatus;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.codes.ConsoleType;
import ps.e7gz.common.codes.FeeTreatment;
import ps.e7gz.common.codes.PlayMode;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.money.Money;
import ps.e7gz.identity.api.CustomerDirectory;

/**
 * The Platform Admin's Global Bookings (FR-ADM-06, Product v5.0 section 51.6; E7-99): every booking of every venue,
 * filtered and searched, and one booking with its full lifecycle history. Read-only commands on the admin connection.
 *
 * <p>The list is one query over the booking with its venue, area and customer names, as the Admin reports read them
 * (E7-104): the search spans all of them, so its page cannot be cut before the names are matched. Newest
 * {@code start_at} first, then id, with the keyset cursor of every booking list ({@link BookingCursor}).
 */
@Component
public class AdminBookings {

    private static final String COLUMNS = """
            SELECT b.id, b.status, b.terminal_reason, b.source, b.venue_id, v.name AS venue_name, a.name AS area_name,
                   b.activity, b.resource_id, b.resource_name_snapshot, b.console_type, b.play_mode, b.customer_id,
                   u.username, u.full_name, CASE WHEN u.anonymised_at IS NULL THEN u.phone_e164 END AS phone,
                   b.manual_customer_name, b.manual_customer_phone, b.business_date, b.start_at, b.end_at,
                   b.nominal_booked_minutes, b.venue_price_total, b.booking_fee_snapshot, b.total_amount,
                   b.fee_treatment, b.created_at
              FROM booking.booking b
              JOIN venue.venue v ON v.id = b.venue_id
              JOIN geo.area a ON a.id = v.area_id
              LEFT JOIN iam.user_account u ON u.id = b.customer_id
             WHERE true""";

    /** The Admin sees every event, those hidden from the venue included (NFR-19 binds the venue surface only). */
    static final String HISTORY = """
            SELECT h.detail_code, h.occurred_at, h.entry_kind, h.from_status, h.to_status, h.terminal_reason,
                   h.event_type
              FROM booking.booking_history h
             WHERE h.booking_id = :id
             ORDER BY h.sequence
            """;

    /** Every filter is optional; {@code from} and {@code to} are stored business dates, inclusive. */
    public record Filter(LocalDate from, LocalDate to, UUID areaId, UUID venueId, Activity activity,
                         BookingStatus status, BookingSource source, String q) {
    }

    /** One booking; the customer fields are null for a Manual Booking, {@code phone} for an anonymised account too. */
    public record Row(UUID bookingId, BookingStatus status, BookingTerminalReason terminalReason, BookingSource source,
                      UUID venueId, String venueName, String areaName, Activity activity, UUID resourceId,
                      String resourceName, ConsoleType consoleType, PlayMode playMode, UUID customerId,
                      String username, String fullName, String phone, String walkInName, String walkInPhone,
                      LocalDate businessDate, Instant startAt, Instant endAt, int durationMinutes, Money venuePrice,
                      Money bookingFee, Money total, FeeTreatment feeTreatment, Instant createdAt) {
    }

    public record Page(List<Row> items, String nextCursor) {
    }

    public record HistoryEntry(BookingHistoryEntry entry, BookingEventDetailCode detailCode) {
    }

    /** @param attendanceResult the stored Attendance Result (FR-ATT-07), null until resolved */
    public record Detail(Row booking, AttendanceResult attendanceResult, List<HistoryEntry> history) {
    }

    private final CommandRunner runner;
    private final AttendanceEvidence attendance;
    private final CustomerDirectory customers;

    AdminBookings(CommandRunner runner, AttendanceEvidence attendance, CustomerDirectory customers) {
        this.runner = runner;
        this.attendance = attendance;
        this.customers = customers;
    }

    /** A malformed cursor, or a {@code to} before {@code from}, is VALIDATION_FAILED. */
    public Page list(UUID adminId, Filter filter, String cursor, Integer limit) {
        if (filter.from() != null && filter.to() != null && filter.to().isBefore(filter.from())) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "to");
        }
        BookingCursor.Position after = BookingCursor.decode(cursor);
        int size = BookingCursor.size(limit);
        List<Row> rows = read(adminId, context -> page(context, filter, after, size + 1));
        boolean more = rows.size() > size;
        List<Row> page = more ? List.copyOf(rows.subList(0, size)) : rows;
        return new Page(page, more ? BookingCursor.encode(new BookingCursor.Position(page.getLast().startAt(),
                page.getLast().bookingId())) : null);
    }

    /** Any booking, any state, any source; an unknown id is NOT_FOUND. */
    public Detail detail(UUID adminId, UUID bookingId) {
        return read(adminId, context -> detail(context, bookingId));
    }

    /** As {@link #detail(UUID, UUID)}, on the caller's own transaction: the answer of a remediation. */
    Detail detail(CommandContext context, UUID bookingId) {
        Row booking = context.jdbc().sql(COLUMNS + " AND b.id = :id").param("id", bookingId)
                .query(AdminBookings::row).optional()
                .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND));
        AttendanceEvidence.Recorded recorded = attendance.of(context, List.of(bookingId)).get(bookingId);
        List<HistoryEntry> history = context.jdbc().sql(HISTORY).param("id", bookingId).query((rs, n) -> {
            String detail = rs.getString("detail_code");
            return new HistoryEntry(BookingHistoryStore.entry(rs, n),
                    detail == null ? null : BookingEventDetailCode.valueOf(detail));
        }).list();
        return new Detail(booking, recorded == null ? null : recorded.result(), history);
    }

    /** Whether the Admin still sees this customer's phone: until the account is anonymised (FR-ACC-10). */
    public boolean customerPhoneShown(CommandContext context, UUID customerId) {
        return context.jdbc().sql("SELECT anonymised_at IS NULL FROM iam.user_account WHERE id = :id")
                .param("id", customerId).query(Boolean.class).single();
    }

    private List<Row> page(CommandContext context, Filter filter, BookingCursor.Position after, int fetch) {
        StringBuilder sql = new StringBuilder(COLUMNS);
        Map<String, Object> params = new HashMap<>();
        where(sql, params, " AND b.business_date >= :from", "from", filter.from());
        where(sql, params, " AND b.business_date <= :to", "to", filter.to());
        where(sql, params, " AND v.area_id = :area", "area", filter.areaId());
        where(sql, params, " AND b.venue_id = :venue", "venue", filter.venueId());
        where(sql, params, " AND b.activity = :activity", "activity", name(filter.activity()));
        where(sql, params, " AND b.status = :status", "status", name(filter.status()));
        where(sql, params, " AND b.source = :source", "source", name(filter.source()));
        if (filter.q() != null && !filter.q().isBlank()) {
            String text = filter.q().strip();
            // strpos, not LIKE: % and _ in q are plain characters (as every admin list, E7-65)
            sql.append(" AND (strpos(lower(v.name), :q) > 0 OR strpos(lower(u.username), :q) > 0"
                    + " OR strpos(lower(u.full_name), :q) > 0");
            params.put("q", text.toLowerCase(Locale.ROOT));
            customers.phone(text).ifPresent(phone -> {
                sql.append(" OR u.phone_e164 = :phone");
                params.put("phone", phone);
            });
            bookingId(text).ifPresent(id -> {
                sql.append(" OR b.id = :bookingId");
                params.put("bookingId", id);
            });
            sql.append(')');
        }
        if (after != null) {
            sql.append(" AND (b.start_at, b.id) < (:afterStart, :afterId)");
            params.put("afterStart", OffsetDateTime.ofInstant(after.startAt(), ZoneOffset.UTC));
            params.put("afterId", after.bookingId());
        }
        sql.append(" ORDER BY b.start_at DESC, b.id DESC LIMIT :fetch");
        params.put("fetch", fetch);
        return context.jdbc().sql(sql.toString()).params(params).query(AdminBookings::row).list();
    }

    private static void where(StringBuilder sql, Map<String, Object> params, String clause, String name,
                              Object value) {
        if (value != null) {
            sql.append(clause);
            params.put(name, value);
        }
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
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

    private <R> R read(UUID adminId, Function<CommandContext, R> body) {
        return runner.run(new Read<>(CommandScope.admin(Objects.requireNonNull(adminId, "adminId"),
                CorrelationId.require(), LockSet.empty()), body));
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), BookingStatus.valueOf(rs.getString("status")),
                code(BookingTerminalReason.class, rs.getString("terminal_reason")),
                BookingSource.valueOf(rs.getString("source")), rs.getObject("venue_id", UUID.class),
                rs.getString("venue_name"), rs.getString("area_name"), Activity.valueOf(rs.getString("activity")),
                rs.getObject("resource_id", UUID.class), rs.getString("resource_name_snapshot"),
                code(ConsoleType.class, rs.getString("console_type")), code(PlayMode.class, rs.getString("play_mode")),
                rs.getObject("customer_id", UUID.class), rs.getString("username"), rs.getString("full_name"),
                rs.getString("phone"), rs.getString("manual_customer_name"), rs.getString("manual_customer_phone"),
                rs.getObject("business_date", LocalDate.class), instant(rs, "start_at"), instant(rs, "end_at"),
                rs.getInt("nominal_booked_minutes"), Money.of(rs.getBigDecimal("venue_price_total")),
                Money.of(rs.getBigDecimal("booking_fee_snapshot")), Money.of(rs.getBigDecimal("total_amount")),
                code(FeeTreatment.class, rs.getString("fee_treatment")), instant(rs, "created_at"));
    }

    private static <E extends Enum<E>> E code(Class<E> type, String value) {
        return value == null ? null : Enum.valueOf(type, value);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    /** A read-only command: SELECT only, no locks. */
    private record Read<R>(CommandScope scope, Function<CommandContext, R> body) implements Command<R> {

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.A_NEW_ACTIVITY_MARKETPLACE;           // no Venue in scope (ADR-022)
        }

        @Override
        public R execute(CommandContext context) {
            return body.apply(context);
        }
    }
}
