package ps.e7gz.booking.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import ps.e7gz.common.codes.BookingTerminalReason;

/**
 * The groups of the canonical Booking Reason Codes (v5.0 §33.2; FRS §2.6), for the terminal-reason report (FR-AUD-11,
 * E7-104 D1). The four non-customer, non-venue groups are "the four operational and platform buckets" of PRD §4.2,
 * so each maps to the OPERATIONAL or PLATFORM cause. A report value, not a database code.
 */
@Schema(enumAsRef = true, name = "TerminalReasonGroup")
public enum TerminalReasonGroup {
    CUSTOMER(TerminalReasonCause.CUSTOMER),
    VENUE(TerminalReasonCause.VENUE),
    OPERATIONAL_INTERRUPTION(TerminalReasonCause.OPERATIONAL),
    PLATFORM_SYSTEM(TerminalReasonCause.PLATFORM),
    TRUST_ACCOUNT(TerminalReasonCause.PLATFORM),
    ADMIN(TerminalReasonCause.PLATFORM);

    private final TerminalReasonCause cause;

    TerminalReasonGroup(TerminalReasonCause cause) {
        this.cause = cause;
    }

    public TerminalReasonCause cause() {
        return cause;
    }

    /**
     * The v5.0 §33.2 group of {@code reason}. Exhaustive with no default branch on purpose: a reason added to the enum
     * does not compile until it is placed in a group, so the report can never hide it under "other".
     */
    public static TerminalReasonGroup of(BookingTerminalReason reason) {
        return switch (Objects.requireNonNull(reason, "reason")) {
            case CUSTOMER_CANCELLED, CUSTOMER_DECLINED_LATE_CONFIRM, CUSTOMER_RECONFIRM_TIMEOUT -> CUSTOMER;
            case VENUE_REJECTED, REJECTED_AFTER_EXPIRY, VENUE_CANCELLED_CONFIRMED_BOOKING, VENUE_CANCELLED_MANUAL_BOOKING,
                 VENUE_DID_NOT_RESPOND_IN_TIME, VENUE_OPENING_HOURS_CHANGED, VENUE_CLOSURE, VENUE_EMERGENCY_CLOSURE,
                 RESOURCE_EMERGENCY_OUTAGE -> VENUE;
            case VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY, RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY,
                 LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY, RESOURCE_OWNER_REVIEW_REQUIRED -> OPERATIONAL_INTERRUPTION;
            case VENUE_ACCOUNT_DISABLED, SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR -> PLATFORM_SYSTEM;
            case USER_BANNED, ACCOUNT_DELETED -> TRUST_ACCOUNT;
            case ADMIN_CANCELLED, ADMIN_CORRECTION, ADMIN_NO_SHOW_REVERSAL -> ADMIN;
        };
    }
}
