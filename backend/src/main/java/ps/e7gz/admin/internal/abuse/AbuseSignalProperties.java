package ps.e7gz.admin.internal.abuse;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * When a pattern is worth a look (PO decision 26 Dec 2026: "balanced"). An operator's setting, not a Product rule:
 * nothing happens to anyone when one is passed. Each percentage also needs a minimum count, so a quiet venue with two
 * bookings raises nothing. Everything is per venue, over the last {@code windowDays}.
 *
 * @param checkInRatePercent        checked in, of the online bookings with an attendance result
 * @param checkInReversalPercent    check-ins reversed, of the check-ins recorded
 * @param verifiedAtVenueCustomers  customers who became Verified Players mostly here
 * @param verifiedAtVenueBookings   "mostly": this many of their last 10 attended bookings before it
 * @param lastMinuteCheckInPercent  check-ins in the last {@code lastMinuteSeconds} before the 15-minute deadline
 * @param latePresentPercent        Mark Present - Late, of the online bookings with an attendance result
 * @param latePresentSameCustomer   Mark Present - Late for one customer at the venue
 * @param latePresentReversals      Mark Present - Late reversed
 * @param sameCustomerAttended      attended bookings of one customer at the venue
 */
@Validated
@ConfigurationProperties("e7gz.abuse-signals")
record AbuseSignalProperties(
        @DefaultValue("30") @Min(1) @Max(366) int windowDays,
        @DefaultValue("98") @Min(1) @Max(100) int checkInRatePercent,
        @DefaultValue("30") @Min(1) int checkInRateMinBookings,
        @DefaultValue("10") @Min(1) @Max(100) int checkInReversalPercent,
        @DefaultValue("3") @Min(1) int checkInReversalMin,
        @DefaultValue("5") @Min(1) int verifiedAtVenueCustomers,
        @DefaultValue("8") @Min(1) @Max(10) int verifiedAtVenueBookings,
        @DefaultValue("30") @Min(1) @Max(100) int lastMinuteCheckInPercent,
        @DefaultValue("10") @Min(1) int lastMinuteCheckInMin,
        @DefaultValue("120") @Min(1) @Max(900) int lastMinuteSeconds,
        @DefaultValue("20") @Min(1) @Max(100) int latePresentPercent,
        @DefaultValue("5") @Min(1) int latePresentMin,
        @DefaultValue("3") @Min(1) int latePresentSameCustomer,
        @DefaultValue("3") @Min(1) int latePresentReversals,
        @DefaultValue("15") @Min(1) int sameCustomerAttended) {
}
