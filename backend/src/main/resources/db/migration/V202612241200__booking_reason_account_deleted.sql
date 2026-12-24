-- =====================================================================================================
-- E7-127 / physical model v1.1.49 — a deleted account's open Online Bookings end CANCELLED / ACCOUNT_DELETED
-- (PCR-016, Product Owner decision 2 Dec 2026). For Product Owner review.
--
-- Before: the anonymisation of a Customer (PCR-002) left the Customer's open Online Bookings as they were, so a Venue
-- could answer, or wait for, somebody whose account no longer exists. PCR-016 item 1 cancels them in the same command,
-- with a new closed reason. This migration only lets the database accept that; the command itself is the application's.
--
-- 1. ACCOUNT_DELETED joins the closed Booking reason list wherever that list is written: the booking, its history and
--    its fee decision. The V1 lists plus that one value, so every stored reason stays valid.
-- 2. booking.expected_fee_treatment: its V1 definition, plus ACCOUNT_DELETED -> NOT_APPLICABLE (item 3: no refund, no
--    charge and no ledger row).
-- 3. booking.guard_booking_transition: its v1.1.34 definition (V202610102240), plus ACCOUNT_DELETED for the four
--    transitions of item 1 - PENDING, VENUE_RESPONSE_EXPIRED, AWAITING_CUSTOMER_CONFIRMATION or CONFIRMED -> CANCELLED -
--    of an Online Booking (item 7: a Manual Booking is not concerned), and from CONFIRMED only while now < startAt: a
--    Booking that has started continues (item 2).
-- 4. booking.assert_late_confirmation_row: its V1 definition, plus ACCOUNT_DELETED among the reasons that may end a Late
--    Confirmation the Customer never answered (AWAITING_CUSTOMER_CONFIRMATION -> CANCELLED).
--
-- Unchanged on purpose: tournament.begin_command, admin.begin_command, iam.anonymise_user and the Ban's own rules; every
-- other constraint, every column, index and trigger. Rows already stored are not touched: a Booking that ended keeps its
-- reason, and nothing is cancelled for an account anonymised before this migration.
-- Grants: CREATE OR REPLACE keeps the functions' grants; the security baseline grants them again after every migration.
-- Engine-lane functions (Booking), for Product Owner review.
-- =====================================================================================================
ALTER TABLE booking.booking DROP CONSTRAINT ck_booking_terminal_reason_values;
ALTER TABLE booking.booking ADD CONSTRAINT ck_booking_terminal_reason_values CHECK ((terminal_reason IS NULL OR terminal_reason IN ('CUSTOMER_CANCELLED','CUSTOMER_DECLINED_LATE_CONFIRM','CUSTOMER_RECONFIRM_TIMEOUT','VENUE_REJECTED','REJECTED_AFTER_EXPIRY','VENUE_CANCELLED_CONFIRMED_BOOKING','VENUE_CANCELLED_MANUAL_BOOKING','VENUE_DID_NOT_RESPOND_IN_TIME','VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE','VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY','RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY','LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY','RESOURCE_OWNER_REVIEW_REQUIRED','VENUE_ACCOUNT_DISABLED','SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR','USER_BANNED','ACCOUNT_DELETED','ADMIN_CANCELLED','ADMIN_CORRECTION','ADMIN_NO_SHOW_REVERSAL')));
ALTER TABLE booking.booking_history DROP CONSTRAINT ck_booking_history_terminal_reason_values;
ALTER TABLE booking.booking_history ADD CONSTRAINT ck_booking_history_terminal_reason_values CHECK ((terminal_reason IS NULL OR terminal_reason IN ('CUSTOMER_CANCELLED','CUSTOMER_DECLINED_LATE_CONFIRM','CUSTOMER_RECONFIRM_TIMEOUT','VENUE_REJECTED','REJECTED_AFTER_EXPIRY','VENUE_CANCELLED_CONFIRMED_BOOKING','VENUE_CANCELLED_MANUAL_BOOKING','VENUE_DID_NOT_RESPOND_IN_TIME','VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE','VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY','RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY','LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY','RESOURCE_OWNER_REVIEW_REQUIRED','VENUE_ACCOUNT_DISABLED','SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR','USER_BANNED','ACCOUNT_DELETED','ADMIN_CANCELLED','ADMIN_CORRECTION','ADMIN_NO_SHOW_REVERSAL')));
ALTER TABLE loyalty.booking_fee_refund DROP CONSTRAINT ck_booking_fee_refund_terminal_reason;
ALTER TABLE loyalty.booking_fee_refund ADD CONSTRAINT ck_booking_fee_refund_terminal_reason CHECK ((terminal_reason IS NULL OR terminal_reason IN ('CUSTOMER_CANCELLED','CUSTOMER_DECLINED_LATE_CONFIRM','CUSTOMER_RECONFIRM_TIMEOUT','VENUE_REJECTED','REJECTED_AFTER_EXPIRY','VENUE_CANCELLED_CONFIRMED_BOOKING','VENUE_CANCELLED_MANUAL_BOOKING','VENUE_DID_NOT_RESPOND_IN_TIME','VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE','VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY','RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY','LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY','RESOURCE_OWNER_REVIEW_REQUIRED','VENUE_ACCOUNT_DISABLED','SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR','USER_BANNED','ACCOUNT_DELETED','ADMIN_CANCELLED','ADMIN_CORRECTION','ADMIN_NO_SHOW_REVERSAL')));

CREATE OR REPLACE FUNCTION booking.expected_fee_treatment(p_terminal_reason text)
RETURNS text
LANGUAGE sql
IMMUTABLE
STRICT
AS $function$
SELECT CASE
    WHEN p_terminal_reason IN ('CUSTOMER_CANCELLED','USER_BANNED') THEN 'CUSTOMER_POLICY'
    WHEN p_terminal_reason = 'VENUE_CANCELLED_MANUAL_BOOKING' THEN 'NOT_APPLICABLE'
    WHEN p_terminal_reason = 'ACCOUNT_DELETED' THEN 'NOT_APPLICABLE'
    WHEN p_terminal_reason IN (
        'CUSTOMER_DECLINED_LATE_CONFIRM',
        'CUSTOMER_RECONFIRM_TIMEOUT',
        'VENUE_REJECTED',
        'REJECTED_AFTER_EXPIRY',
        'VENUE_CANCELLED_CONFIRMED_BOOKING',
        'VENUE_DID_NOT_RESPOND_IN_TIME',
        'VENUE_OPENING_HOURS_CHANGED',
        'VENUE_CLOSURE',
        'VENUE_EMERGENCY_CLOSURE',
        'RESOURCE_EMERGENCY_OUTAGE',
        'VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY',
        'RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY',
        'LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY',
        'RESOURCE_OWNER_REVIEW_REQUIRED',
        'VENUE_ACCOUNT_DISABLED',
        'SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR',
        'ADMIN_CANCELLED',
        'ADMIN_CORRECTION',
        'ADMIN_NO_SHOW_REVERSAL'
    ) THEN 'FULL_REFUND'
    ELSE NULL
END;
$function$;

CREATE OR REPLACE FUNCTION booking.guard_booking_transition()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $function$
DECLARE r text := NEW.terminal_reason; ok boolean := false;
BEGIN
 IF NEW.status IS NOT DISTINCT FROM OLD.status THEN
   IF OLD.status IN ('COMPLETED','REJECTED','CANCELLED') AND NEW.terminal_reason IS DISTINCT FROM OLD.terminal_reason THEN
     RAISE EXCEPTION 'Terminal Booking reason is immutable';
   END IF;
   RETURN NEW;
 END IF;
 IF OLD.status IN ('COMPLETED','REJECTED','CANCELLED') THEN
   RAISE EXCEPTION 'Terminal Booking state % is immutable',OLD.status;
 END IF;
 ok := CASE
  WHEN OLD.status='PENDING' AND NEW.status IN ('CONFIRMED','VENUE_RESPONSE_EXPIRED') THEN true
  WHEN OLD.status='PENDING' AND NEW.status='REJECTED' THEN r='VENUE_REJECTED'
  WHEN OLD.status='PENDING' AND NEW.status='CANCELLED' THEN r IN ('CUSTOMER_CANCELLED','USER_BANNED','VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE',
       'VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','RESOURCE_OWNER_REVIEW_REQUIRED','VENUE_RESPONSE_INTERRUPTED_BY_EMERGENCY',
       'RESOURCE_RESPONSE_INTERRUPTED_BY_EMERGENCY','ADMIN_CANCELLED','ADMIN_CORRECTION')
    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: releases the resource and the commitment
  WHEN OLD.status='VENUE_RESPONSE_EXPIRED' AND NEW.status='AWAITING_CUSTOMER_CONFIRMATION' THEN true
  WHEN OLD.status='VENUE_RESPONSE_EXPIRED' AND NEW.status='REJECTED' THEN r='REJECTED_AFTER_EXPIRY'
  WHEN OLD.status='VENUE_RESPONSE_EXPIRED' AND NEW.status='CANCELLED' THEN r IN ('RESOURCE_OWNER_REVIEW_REQUIRED','RESOURCE_EMERGENCY_OUTAGE',
       'VENUE_EMERGENCY_CLOSURE','VENUE_ACCOUNT_DISABLED','VENUE_DID_NOT_RESPOND_IN_TIME','ADMIN_CANCELLED','ADMIN_CORRECTION')
    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: no Late Confirm can follow
  WHEN OLD.status='AWAITING_CUSTOMER_CONFIRMATION' AND NEW.status='CONFIRMED' THEN true
  WHEN OLD.status='AWAITING_CUSTOMER_CONFIRMATION' AND NEW.status='CANCELLED' THEN r IN ('CUSTOMER_DECLINED_LATE_CONFIRM','CUSTOMER_RECONFIRM_TIMEOUT',
       'VENUE_ACCOUNT_DISABLED','USER_BANNED','VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE','VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE',
       'RESOURCE_OWNER_REVIEW_REQUIRED','LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY','ADMIN_CANCELLED','ADMIN_CORRECTION')
    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: releases the hold and the commitment
  WHEN OLD.status='CONFIRMED' AND NEW.status IN ('ACTIVE','NO_SHOW') THEN NOT (NEW.status='NO_SHOW' AND NEW.source='MANUAL')
  WHEN OLD.status='CONFIRMED' AND NEW.status='CANCELLED' THEN
       (NEW.source='ONLINE' AND r IN ('CUSTOMER_CANCELLED','VENUE_CANCELLED_CONFIRMED_BOOKING','USER_BANNED'))
    OR (NEW.source='MANUAL' AND r='VENUE_CANCELLED_MANUAL_BOOKING')
    OR r IN ('VENUE_OPENING_HOURS_CHANGED','VENUE_CLOSURE','VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','RESOURCE_OWNER_REVIEW_REQUIRED',
             'SYSTEM_RESOURCE_STATE_INTEGRITY_ERROR','ADMIN_CANCELLED','ADMIN_CORRECTION')
    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: before Start only (below)
  WHEN OLD.status='ACTIVE' AND NEW.status='COMPLETED' THEN true
  WHEN OLD.status='ACTIVE' AND NEW.status='NO_SHOW' THEN NEW.source='ONLINE'
  WHEN OLD.status='ACTIVE' AND NEW.status='CANCELLED' THEN r IN ('VENUE_EMERGENCY_CLOSURE','RESOURCE_EMERGENCY_OUTAGE','RESOURCE_OWNER_REVIEW_REQUIRED',
       'ADMIN_CANCELLED','ADMIN_CORRECTION')
    OR (NEW.source='MANUAL' AND r='VENUE_CANCELLED_MANUAL_BOOKING')  -- PCR-007; actor checked at commit (below)
  WHEN OLD.status='NO_SHOW' AND NEW.status='CANCELLED' THEN r='ADMIN_NO_SHOW_REVERSAL'
  WHEN OLD.status='NO_SHOW' AND NEW.status='COMPLETED' THEN true
  ELSE false END;
 IF NOT COALESCE(ok,false) THEN
   RAISE EXCEPTION 'Invalid Booking transition % -> % (reason %)',OLD.status,NEW.status,COALESCE(r,'none');
 END IF;
 -- Product §29.1: Customer cancellation only while now < startAt.
 IF r='CUSTOMER_CANCELLED' AND now() >= OLD.start_at THEN
   RAISE EXCEPTION 'Customer cancellation is disabled at/after Start Time';
 END IF;
 -- PCR-016 item 1: account deletion cancels a CONFIRMED Booking only while now < startAt; a started one continues.
 IF OLD.status='CONFIRMED' AND NEW.status='CANCELLED' AND r='ACCOUNT_DELETED' AND now() >= OLD.start_at THEN
   RAISE EXCEPTION 'Account deletion cancels a CONFIRMED Booking only before Start Time';
 END IF;
 -- FRS §2.1: NO_SHOW reversal -> CANCELLED before original endAt, -> COMPLETED after it.
 IF OLD.status='NO_SHOW' AND NEW.status='CANCELLED' AND now() >= OLD.end_at THEN
   RAISE EXCEPTION 'No-show reversal after original endAt resolves to COMPLETED';
 END IF;
 IF OLD.status='NO_SHOW' AND NEW.status='COMPLETED' AND now() < OLD.end_at THEN
   RAISE EXCEPTION 'No-show reversal before original endAt resolves to CANCELLED/ADMIN_NO_SHOW_REVERSAL';
 END IF;
 RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION booking.assert_late_confirmation_row(p_late_confirmation_id uuid)
RETURNS void
LANGUAGE plpgsql
AS $function$
DECLARE
    lc booking.late_confirmation%ROWTYPE;
    b booking.booking%ROWTYPE;
    h inventory.resource_reservation%ROWTYPE;
    v_booking_reservation_exists boolean;
    v_booking_reservation_active boolean;
BEGIN
    SELECT * INTO lc FROM booking.late_confirmation WHERE id = p_late_confirmation_id;
    IF NOT FOUND THEN
        RETURN;
    END IF;

    SELECT * INTO b FROM booking.booking WHERE id = lc.booking_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Late Confirmation Booking does not exist';
    END IF;
    IF b.source <> 'ONLINE' OR b.customer_id IS NULL THEN
        RAISE EXCEPTION 'Late Confirmation is valid only for an Online customer Booking';
    END IF;

    SELECT * INTO h FROM inventory.resource_reservation WHERE id = lc.hold_reservation_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Late Confirmation hold reservation does not exist';
    END IF;
    IF h.reservation_type <> 'LATE_CONFIRM_HOLD'
       OR h.booking_id IS DISTINCT FROM lc.booking_id
       OR h.resource_id IS DISTINCT FROM b.resource_id
       OR h.planned_start IS DISTINCT FROM b.start_at
       OR h.planned_end IS DISTINCT FROM b.end_at THEN
        RAISE EXCEPTION 'Late Confirmation must own a matching LATE_CONFIRM_HOLD for the same Booking/Resource/interval';
    END IF;

    IF lc.expires_at > b.start_at THEN
        RAISE EXCEPTION 'Late Confirmation deadline may never exceed the original Booking startAt';
    END IF;

    SELECT EXISTS (
        SELECT 1
          FROM inventory.resource_reservation r
         WHERE r.booking_id = b.id
           AND r.resource_id = b.resource_id
           AND r.reservation_type = 'BOOKING'
           AND r.planned_start = b.start_at
           AND r.planned_end = b.end_at
    ), EXISTS (
        SELECT 1
          FROM inventory.resource_reservation r
         WHERE r.booking_id = b.id
           AND r.resource_id = b.resource_id
           AND r.reservation_type = 'BOOKING'
           AND r.active_flag = true
           AND r.planned_start = b.start_at
           AND r.planned_end = b.end_at
    )
      INTO v_booking_reservation_exists, v_booking_reservation_active;

    IF lc.closed_at IS NULL THEN
        IF lc.customer_response IS NOT NULL OR lc.responded_at IS NOT NULL THEN
            RAISE EXCEPTION 'open Late Confirmation cannot already contain a Customer response';
        END IF;
        IF b.status <> 'AWAITING_CUSTOMER_CONFIRMATION' OR NOT h.active_flag THEN
            RAISE EXCEPTION 'open Late Confirmation requires AWAITING_CUSTOMER_CONFIRMATION and an active hold';
        END IF;
        RETURN;
    END IF;

    IF h.active_flag THEN
        RAISE EXCEPTION 'closed Late Confirmation requires its temporary hold to be released';
    END IF;

    IF lc.customer_response = 'ACCEPTED' THEN
        IF b.status NOT IN ('CONFIRMED','ACTIVE','COMPLETED','CANCELLED','NO_SHOW') THEN
            RAISE EXCEPTION 'accepted Late Confirmation has an invalid current Booking state %', b.status;
        END IF;
        IF NOT v_booking_reservation_exists THEN
            RAISE EXCEPTION 'accepted Late Confirmation requires a historical canonical BOOKING reservation';
        END IF;
        IF b.status IN ('CONFIRMED','ACTIVE') AND NOT v_booking_reservation_active THEN
            RAISE EXCEPTION 'accepted Late Confirmation with a live Booking requires an active canonical BOOKING reservation';
        END IF;
    ELSIF lc.customer_response = 'DECLINED' THEN
        IF b.status <> 'CANCELLED' OR b.terminal_reason <> 'CUSTOMER_DECLINED_LATE_CONFIRM' THEN
            RAISE EXCEPTION 'declined Late Confirmation requires matching CANCELLED outcome';
        END IF;
    ELSIF lc.customer_response = 'TIMED_OUT' THEN
        IF b.status <> 'CANCELLED' OR b.terminal_reason <> 'CUSTOMER_RECONFIRM_TIMEOUT' THEN
            RAISE EXCEPTION 'timed-out Late Confirmation requires matching CANCELLED outcome';
        END IF;
    ELSE
        IF b.status <> 'CANCELLED'
           OR b.terminal_reason NOT IN (
                'VENUE_ACCOUNT_DISABLED',
                'USER_BANNED',
                'ACCOUNT_DELETED',
                'VENUE_OPENING_HOURS_CHANGED',
                'VENUE_CLOSURE',
                'VENUE_EMERGENCY_CLOSURE',
                'RESOURCE_EMERGENCY_OUTAGE',
                'RESOURCE_OWNER_REVIEW_REQUIRED',
                'LATE_CONFIRM_INTERRUPTED_BY_EMERGENCY',
                'ADMIN_CANCELLED',
                'ADMIN_CORRECTION'
           ) THEN
            RAISE EXCEPTION 'Late Confirmation closed without Customer response requires a Product-defined AWAITING cancellation outcome';
        END IF;
    END IF;
END;
$function$;
