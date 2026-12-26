package ps.e7gz.booking.internal;

import ps.e7gz.audit.api.AuditAction;
import ps.e7gz.audit.api.AuditPayloadAllowlist;

/**
 * Audit actions owned by Booking. The constant name is the persisted {@code audit_event.action}; the subject is the
 * booking. The row's structured columns carry the transition, the venue and the Owner Password outcome, never the
 * password (NFR-21); only an Admin correction has a payload.
 */
enum BookingAuditAction implements AuditAction {

    /**
     * The venue cancelled a CONFIRMED Online Booking with the Owner Password (FR-VEN-03, E7-114): actor the venue
     * account, previous / new state CONFIRMED / CANCELLED, owner_password_outcome = SUCCESS (FR-VEN-05). Written in the
     * cancellation's transaction, so it exists only if the cancellation committed; a refused Owner Password is audited
     * by the Owner Password gate.
     */
    VENUE_CANCELLED_CONFIRMED_BOOKING,

    /** The Platform Admin's three remediations (FRS section 2.10, E7-99), each with its mandatory reason (FR-AUD-06). */
    ADMIN_CANCELLED_BOOKING,
    ADMIN_TERMINATED_ACTIVE_BOOKING,
    /** Its payload is whether a service failure was established, so whether the Booking Fee is refunded (FRS 2.6). */
    ADMIN_CORRECTED_BOOKING;

    static final String SERVICE_FAILURE = "serviceFailure";

    @Override
    public String subjectType() {
        return "BOOKING";
    }

    @Override
    public AuditPayloadAllowlist payloadAllowlist() {
        return this == ADMIN_CORRECTED_BOOKING ? AuditPayloadAllowlist.of(SERVICE_FAILURE)
                : AuditPayloadAllowlist.none();
    }

    @Override
    public boolean requiresReason() {
        return this != VENUE_CANCELLED_CONFIRMED_BOOKING;
    }
}
