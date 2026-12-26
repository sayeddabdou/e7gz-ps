package ps.e7gz.admin.internal.abuse;

/**
 * The attendance signals of arch 11 section 5.6. The ninth, three tournament cancellations by resource emergency in 30
 * days, is raised by the database itself ({@code TOURNAMENT_CANCELLATION_ABUSE}).
 *
 * <p>Each query answers one row per venue (or per customer at a venue) past the configured threshold:
 * {@code venue_id}, {@code user_id} (null for a venue-wide signal), {@code matched} and {@code total} (null when the
 * signal is a plain count).
 */
enum AbuseSignal {

    CHECK_IN_RATE("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) FILTER (WHERE checked_in) AS matched, count(*) AS total
              FROM outcome GROUP BY venue_id
            HAVING count(*) >= :checkInRateMinBookings
               AND count(*) FILTER (WHERE checked_in) * 100 >= :checkInRatePercent * count(*)"""),

    CHECK_IN_REVERSALS("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) FILTER (WHERE event_type = 'CHECK_IN_REVERSED') AS matched,
                   count(*) FILTER (WHERE event_type = 'CHECK_IN_RECORDED') AS total
              FROM event GROUP BY venue_id
            HAVING count(*) FILTER (WHERE event_type = 'CHECK_IN_REVERSED') >= :checkInReversalMin
               AND count(*) FILTER (WHERE event_type = 'CHECK_IN_REVERSED') * 100
                   >= :checkInReversalPercent * count(*) FILTER (WHERE event_type = 'CHECK_IN_RECORDED')"""),

    /** Who became VERIFIED in the window, by the venue most of their last 10 attended bookings until then were at. */
    VERIFIED_PLAYER_CONCENTRATION("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) AS matched, NULL::bigint AS total
              FROM (SELECT v.user_id, last10.venue_id
                      FROM (SELECT user_id, min(occurred_at) AS verified_at FROM trust.verified_player_transition
                             WHERE to_status = 'VERIFIED' AND occurred_at > :from AND occurred_at <= :now
                             GROUP BY user_id) v
                     CROSS JOIN LATERAL (
                           SELECT b.venue_id FROM booking.booking b
                             JOIN attendance.attendance_record a ON a.booking_id = b.id AND a.result = 'ATTENDED'
                            WHERE b.customer_id = v.user_id AND b.source = 'ONLINE' AND b.end_at <= v.verified_at
                            ORDER BY b.end_at DESC, b.id LIMIT 10) last10
                     GROUP BY v.user_id, last10.venue_id
                    HAVING count(*) >= :verifiedAtVenueBookings) mostly_here
             GROUP BY venue_id
            HAVING count(*) >= :verifiedAtVenueCustomers"""),

    /** FR-ATT-02: check-in closes 15 minutes after the start. */
    LAST_MINUTE_CHECK_INS("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) FILTER (WHERE last_minute) AS matched, count(*) AS total
              FROM (SELECT venue_id, check_in_at >= start_at + interval '15 minutes'
                                                    - make_interval(secs => :lastMinuteSeconds) AS last_minute
                      FROM outcome WHERE checked_in) check_in
             GROUP BY venue_id
            HAVING count(*) FILTER (WHERE last_minute) >= :lastMinuteCheckInMin
               AND count(*) FILTER (WHERE last_minute) * 100 >= :lastMinuteCheckInPercent * count(*)"""),

    LATE_PRESENT_RATE("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) FILTER (WHERE late_present) AS matched, count(*) AS total
              FROM outcome GROUP BY venue_id
            HAVING count(*) FILTER (WHERE late_present) >= :latePresentMin
               AND count(*) FILTER (WHERE late_present) * 100 >= :latePresentPercent * count(*)"""),

    LATE_PRESENT_SAME_CUSTOMER("""
            SELECT venue_id, customer_id AS user_id, count(*) AS matched, NULL::bigint AS total
              FROM outcome WHERE late_present GROUP BY venue_id, customer_id
            HAVING count(*) >= :latePresentSameCustomer"""),

    LATE_PRESENT_REVERSALS("""
            SELECT venue_id, NULL::uuid AS user_id, count(*) AS matched, NULL::bigint AS total
              FROM event WHERE event_type = 'LATE_PRESENT_REVERSED' GROUP BY venue_id
            HAVING count(*) >= :latePresentReversals"""),

    REPEATED_CUSTOMER_AT_VENUE("""
            SELECT venue_id, customer_id AS user_id, count(*) AS matched, NULL::bigint AS total
              FROM outcome WHERE result = 'ATTENDED' GROUP BY venue_id, customer_id
            HAVING count(*) >= :sameCustomerAttended""");

    /**
     * {@code outcome}: the online bookings that ended in the window with an attendance result, evidence that was
     * reversed not counted. {@code event}: the attendance events of the window, reversals included.
     */
    private static final String FACTS = """
            WITH outcome AS (
                SELECT b.venue_id, b.customer_id, b.start_at, a.result, a.check_in_at,
                       a.check_in_at IS NOT NULL AND a.check_in_reversed_at IS NULL AS checked_in,
                       a.late_present_at IS NOT NULL AND a.late_present_reversed_at IS NULL AS late_present
                  FROM booking.booking b JOIN attendance.attendance_record a ON a.booking_id = b.id
                 WHERE b.source = 'ONLINE' AND b.end_at > :from AND b.end_at <= :now
                   AND a.result IS NOT NULL AND a.result <> 'NOT_APPLICABLE'),
            event AS (
                SELECT b.venue_id, h.event_type
                  FROM booking.booking_history h JOIN booking.booking b ON b.id = h.booking_id
                 WHERE b.source = 'ONLINE' AND h.entry_kind = 'BOOKING_EVENT'
                   AND h.occurred_at > :from AND h.occurred_at <= :now)
            """;

    private final String query;

    AbuseSignal(String query) {
        this.query = query;
    }

    String sql() {
        return FACTS + query;
    }
}
