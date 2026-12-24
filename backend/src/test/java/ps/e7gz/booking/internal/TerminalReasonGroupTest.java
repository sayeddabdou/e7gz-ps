package ps.e7gz.booking.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.booking.internal.TerminalReasonGroup.ADMIN;
import static ps.e7gz.booking.internal.TerminalReasonGroup.CUSTOMER;
import static ps.e7gz.booking.internal.TerminalReasonGroup.OPERATIONAL_INTERRUPTION;
import static ps.e7gz.booking.internal.TerminalReasonGroup.PLATFORM_SYSTEM;
import static ps.e7gz.booking.internal.TerminalReasonGroup.TRUST_ACCOUNT;
import static ps.e7gz.booking.internal.TerminalReasonGroup.VENUE;

import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.codes.BookingTerminalReason;

/**
 * E7-104 (D1): every terminal reason has the group of v5.0 §33.2 and the FR-AUD-11 cause derived from it. The table is
 * written out reason by reason, so a new reason fails here as well as in the exhaustive switch.
 */
class TerminalReasonGroupTest {

    private static final Map<BookingTerminalReason, TerminalReasonGroup> EXPECTED =
            new EnumMap<>(BookingTerminalReason.class);

    static {
        EXPECTED.put(BookingTerminalReason.CUSTOMER_CANCELLED, CUSTOMER);
        EXPECTED.put(BookingTerminalReason.CUSTOMER_DECLINED_LATE_CONFIRM, CUSTOMER);
        EXPECTED.put(BookingTerminalReason.CUSTOMER_RECONFIRM_TIMEOUT, CUSTOMER);
        EXPECTED.put(BookingTerminalReason.VENUE_REJECTED, VENUE);
        EXPECTED.put(BookingTerminalReason.REJECTED_AFTER_EXPIRY, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_CANCELLED_CONFIRMED_BOOKING, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_CANCELLED_MANUAL_BOOKING, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_DID_NOT_RESPOND_IN_TIME, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_OPENING_HOURS_CHANGED, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_CLOSURE, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_EMERGENCY_CLOSURE, VENUE);
        EXPECTED.put(BookingTerminalReason.RESOURCE_EMERGENCY_OUTAGE, VENUE);
        EXPECTED.put(BookingTerminalReason.VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY, OPERATIONAL_INTERRUPTION);
        EXPECTED.put(BookingTerminalReason.RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY, OPERATIONAL_INTERRUPTION);
        EXPECTED.put(BookingTerminalReason.LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY, OPERATIONAL_INTERRUPTION);
        EXPECTED.put(BookingTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, OPERATIONAL_INTERRUPTION);
        EXPECTED.put(BookingTerminalReason.VENUE_ACCOUNT_DISABLED, PLATFORM_SYSTEM);
        EXPECTED.put(BookingTerminalReason.SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR, PLATFORM_SYSTEM);
        EXPECTED.put(BookingTerminalReason.USER_BANNED, TRUST_ACCOUNT);
        EXPECTED.put(BookingTerminalReason.ACCOUNT_DELETED, TRUST_ACCOUNT); // PCR-016 items 3 and 5
        EXPECTED.put(BookingTerminalReason.ADMIN_CANCELLED, ADMIN);
        EXPECTED.put(BookingTerminalReason.ADMIN_CORRECTION, ADMIN);
        EXPECTED.put(BookingTerminalReason.ADMIN_NO_SHOW_REVERSAL, ADMIN);
    }

    @Test
    void everyReasonHasItsV5Group() {
        assertThat(EXPECTED).as("the table covers every reason").hasSize(BookingTerminalReason.values().length);
        for (BookingTerminalReason reason : BookingTerminalReason.values()) {
            assertThat(TerminalReasonGroup.of(reason)).as(reason.name()).isEqualTo(EXPECTED.get(reason));
        }
    }

    @Test
    void theFourCausesOfFrAud11FollowTheGroups() {
        assertThat(CUSTOMER.cause()).isEqualTo(TerminalReasonCause.CUSTOMER);
        assertThat(VENUE.cause()).isEqualTo(TerminalReasonCause.VENUE);
        assertThat(OPERATIONAL_INTERRUPTION.cause()).isEqualTo(TerminalReasonCause.OPERATIONAL);
        assertThat(PLATFORM_SYSTEM.cause()).isEqualTo(TerminalReasonCause.PLATFORM);
        assertThat(TRUST_ACCOUNT.cause()).isEqualTo(TerminalReasonCause.PLATFORM);
        assertThat(ADMIN.cause()).isEqualTo(TerminalReasonCause.PLATFORM);
    }

    @Test
    void operationalAndPlatformAreTheFourBucketsOfTheOperationalRate() {
        assertThat(TerminalReasonCause.OPERATIONAL.operationallyCaused()).isTrue();
        assertThat(TerminalReasonCause.PLATFORM.operationallyCaused()).isTrue();
        assertThat(TerminalReasonCause.CUSTOMER.operationallyCaused()).isFalse();
        assertThat(TerminalReasonCause.VENUE.operationallyCaused()).isFalse();
    }
}
