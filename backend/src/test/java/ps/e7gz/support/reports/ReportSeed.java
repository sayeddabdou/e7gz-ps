package ps.e7gz.support.reports;

import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.aResource;
import static ps.e7gz.support.fixtures.Fixtures.aUser;
import static ps.e7gz.support.fixtures.Fixtures.aVenue;
import static ps.e7gz.support.fixtures.Fixtures.aVenueAccount;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ps.e7gz.common.codes.Activity;
import ps.e7gz.common.codes.ConsoleType;
import ps.e7gz.support.PostgresTestContainer;

/**
 * E7-104 - a hand-computable history for the report tests: bookings in any status, their status history, attendance
 * records and tournaments, planted as SQL on one migrator connection with {@code session_replication_role = replica}
 * (the pattern of {@code VenueOverviewHttpTest}), so the lifecycle guards and foreign keys do not refuse fixed-date
 * rows while every CHECK still applies. Venues, accounts and rooms come from the shared builders.
 */
public final class ReportSeed {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    private static final Set<String> HELD = Set.of("PENDING", "AWAITING_CUSTOMER_CONFIRMATION", "CONFIRMED", "ACTIVE");
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "REJECTED", "CANCELLED", "NO_SHOW");

    private static final JdbcClient PLANT = planter();

    private ReportSeed() {
    }

    /** A venue with its account, one PS5 room and one billiards table. */
    public record Venue(UUID id, UUID account, UUID playStation, UUID billiards) {

        public UUID room(Activity activity) {
            return switch (activity) {
                case PLAYSTATION -> playStation;
                case BILLIARDS -> billiards;
                case PING_PONG -> throw new IllegalArgumentException("no ping-pong table in the seed");
            };
        }
    }

    public static Venue venue(String name) {
        UUID venue = aVenue().active().named(name).create().id();
        UUID account = aVenueAccount().forVenue(venue).create().id();
        UUID playStation = aResource().at(venue).playStation(ConsoleType.PS5).named("Room 1").create().id();
        UUID billiards = aResource().at(venue).billiards().named("Table 1").create().id();
        return new Venue(venue, account, playStation, billiards);
    }

    /** A 60-minute PlayStation booking at 18:00 Cairo on {@code businessDate}, 100.00 an hour. */
    public static UUID booking(Venue venue, String source, String status, String reason, String businessDate) {
        return booking(venue, Activity.PLAYSTATION, source, status, reason, businessDate, 60, "100.00");
    }

    /**
     * {@code booking.booking} with the money arithmetic of its CHECKs (venue price = hourly x minutes / 60 at scale 2;
     * online carries a 5.00 Booking Fee, never revenue), starting 18:00 Cairo on {@code businessDate}. REJECTED and
     * CANCELLED need {@code reason}; the fee treatment is the reason's (FR-PTS-15/16, PCR-016 item 3). Each online
     * booking has its own Customer, so commitments never overlap.
     */
    public static UUID booking(Venue venue, Activity activity, String source, String status, String reason,
                               String businessDate, int minutes, String hourly) {
        UUID id = UUID.randomUUID();
        Instant start = LocalDateTime.parse(businessDate + "T18:00").atZone(CAIRO).toInstant();
        Instant end = start.plusSeconds(minutes * 60L);
        boolean online = "ONLINE".equals(source);
        BigDecimal rate = new BigDecimal(hourly);
        BigDecimal price = rate.multiply(BigDecimal.valueOf(minutes)).divide(BigDecimal.valueOf(60), 2,
                RoundingMode.HALF_UP);
        BigDecimal fee = online ? new BigDecimal("5.00") : new BigDecimal("0.00");
        boolean playStation = activity == Activity.PLAYSTATION;
        String feeTreatment = reason == null ? null
                : !online || "ACCOUNT_DELETED".equals(reason) ? "NOT_APPLICABLE"
                : Set.of("CUSTOMER_CANCELLED", "USER_BANNED").contains(reason) ? "CUSTOMER_POLICY" : "FULL_REFUND";
        PLANT.sql("""
                        INSERT INTO booking.booking (id, venue_id, resource_id, customer_id, source, status, activity,
                                                     console_type, play_mode, resource_name_snapshot, start_at, end_at,
                                                     nominal_booked_minutes, hourly_price_snapshot, venue_price_total,
                                                     booking_fee_snapshot, total_amount, business_date,
                                                     commitment_period, terminal_reason, terminal_at, fee_treatment,
                                                     venue_reject_reason_text, created_at)
                        VALUES (:id, :venue, :room, :customer, :source, :status, :activity, :console, :playMode,
                                'Room 1', :start, :end, :minutes, :rate, :price, :fee, :total, :businessDate,
                                CASE WHEN :held THEN tstzrange(CAST(:start AS timestamptz), CAST(:end AS timestamptz),
                                                               '[)') END,
                                :reason, :terminalAt, :feeTreatment, :rejectText, :createdAt)""")
                .param("id", id).param("venue", venue.id()).param("room", venue.room(activity))
                .param("customer", online ? aUser().verified().create().id() : null)
                .param("source", source).param("status", status).param("activity", activity.name())
                .param("console", playStation ? "PS5" : null).param("playMode", playStation ? "SINGLE" : null)
                .param("start", utc(start)).param("end", utc(end)).param("minutes", minutes).param("rate", rate)
                .param("price", price).param("fee", fee).param("total", price.add(fee))
                .param("businessDate", LocalDate.parse(businessDate))
                .param("held", online && HELD.contains(status))
                .param("reason", reason).param("terminalAt", TERMINAL.contains(status) ? utc(end) : null)
                .param("feeTreatment", feeTreatment)
                .param("rejectText", "VENUE_REJECTED".equals(reason) ? "Room busy" : null)
                .param("createdAt", utc(start.minusSeconds(86_400)))
                .update();
        return id;
    }

    /** A STATUS_TRANSITION history row; {@code reason} only for a move to REJECTED / CANCELLED. */
    public static void transition(UUID booking, int sequence, String from, String to, String reason) {
        PLANT.sql("""
                        INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind,
                                                             from_status, to_status, terminal_reason, actor_type,
                                                             correlation_id)
                        VALUES (gen_random_uuid(), :booking, :sequence, now(), 'STATUS_TRANSITION', :from, :to,
                                :reason, 'SYSTEM', gen_random_uuid())""")
                .param("booking", booking).param("sequence", sequence).param("from", from).param("to", to)
                .param("reason", reason)
                .update();
    }

    /** The booking's attendance record with {@code result}; null leaves it unresolved. */
    public static void attendance(UUID booking, String result) {
        PLANT.sql("""
                        INSERT INTO attendance.attendance_record (id, booking_id, result, resolved_at)
                        VALUES (gen_random_uuid(), :booking, :result, CASE WHEN :resolved THEN now() END)""")
                .param("booking", booking).param("result", result).param("resolved", result != null)
                .update();
    }

    /**
     * A venue-hosted public tournament, 120 minutes from 18:00 Cairo on {@code businessDate}, whose stored venue cost
     * is {@code venueCost}. CANCELLED carries {@code VENUE_CANCELLED}.
     */
    public static UUID tournament(Venue venue, Activity activity, String status, String venueCost,
                                  String businessDate) {
        return tournament(venue.id(), activity, status, venueCost, businessDate);
    }

    /** {@link #tournament(Venue, Activity, String, String, String)} for a venue planted elsewhere. */
    public static UUID tournament(UUID venueId, Activity activity, String status, String venueCost,
                                  String businessDate) {
        UUID id = UUID.randomUUID();
        Instant start = LocalDateTime.parse(businessDate + "T18:00").atZone(CAIRO).toInstant();
        PLANT.sql("""
                        INSERT INTO tournament.tournament (id, venue_id, host_type, activity, play_mode, status,
                                                           capacity, created_at, start_at, end_at, nominal_minutes,
                                                           checkpoint_at, visibility, venue_cost_total,
                                                           creation_fee_snapshot, entry_fee, prize, business_date,
                                                           operating_session_id, terminal_reason)
                        VALUES (:id, :venue, 'VENUE', :activity, :playMode, :status, 8, :created, :start,
                                CAST(:start AS timestamptz) + interval '120 minutes', 120,
                                CAST(:start AS timestamptz) - interval '1 hour', 'PUBLIC', :cost, 0, 0, 0,
                                :businessDate, gen_random_uuid(), :reason)""")
                .param("id", id).param("venue", venueId).param("activity", activity.name())
                .param("playMode", activity == Activity.PLAYSTATION ? "SINGLE" : null).param("status", status)
                .param("created", utc(start.minusSeconds(86_400))).param("start", utc(start))
                .param("cost", new BigDecimal(venueCost)).param("businessDate", LocalDate.parse(businessDate))
                .param("reason", "CANCELLED".equals(status) ? "VENUE_CANCELLED" : null)
                .update();
        return id;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static JdbcClient planter() {
        SingleConnectionDataSource source = new SingleConnectionDataSource(
                PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR, MIGRATOR, true);
        JdbcClient client = JdbcClient.create(source);
        client.sql("SET session_replication_role = replica").update();
        return client;
    }
}
