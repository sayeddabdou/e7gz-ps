-- Upgrade-path seed, loaded right after V202612241200 (PCR-016, v1.1.49): a Customer whose account a Platform Admin
-- deleted, and the PENDING request that deletion cancelled - ACCOUNT_DELETED in all three closed lists: the booking, its
-- history and its fee decision (10.00 charged at creation, nothing given back) - so every later migration also runs over
-- the new reason. The account is an ordinary insert, so its Loyalty accounts come with it and the commit checks the fee
-- decision (loyalty.assert_user); the rest is written with the triggers off, because an Online Booking needs its full
-- intake and an anonymisation its Admin command, which a plain seed cannot run (as for V202610251200). Run as the owner,
-- in one transaction - test setup only.

DO $seed_v1_1_49$
DECLARE
 uid uuid := '5afe0000-0000-4000-8000-000000000490';
 bid uuid := '5afe0000-0000-4000-8000-000000000491';
 cancelled uuid := '5afe0000-0000-4000-8000-000000000493';
 decided uuid := '5afe0000-0000-4000-8000-000000000494';
 adm uuid := '5afe0000-0000-4000-8000-000000000051';
 correlation uuid := '5afe0000-0000-4000-8000-000000000495';
 at timestamptz := '2026-12-24 12:00:00+00';
BEGIN
 INSERT INTO iam.user_account (id, full_name, username, phone_e164, email, password_hash, phone_verified,
                               phone_verified_at, email_verified, referral_code, joined_at)
 VALUES (uid, 'Seed Deleted Customer', 'seeddeleted', '+201001234569', 'seed-deleted@example.com', 'x', true,
         '2026-12-01 10:00:00+00', false, 'SEEDREF3', '2026-12-01 10:00:00+00');

 PERFORM set_config('session_replication_role', 'replica', true);
 INSERT INTO booking.booking (id, venue_id, resource_id, customer_id, source, status, activity, console_type, play_mode,
                              resource_name_snapshot, start_at, end_at, nominal_booked_minutes, hourly_price_snapshot,
                              venue_price_total, booking_fee_snapshot, total_amount, business_date, session_timezone,
                              terminal_reason, terminal_at, fee_treatment, created_at)
 VALUES (bid, '5afe0000-0000-4000-8000-000000000011', '5afe0000-0000-4000-8000-000000000061', uid, 'ONLINE', 'CANCELLED',
         'PLAYSTATION', 'PS5', 'SINGLE', 'Room 1', '2031-03-05 14:00:00+00', '2031-03-05 15:00:00+00', 60, 100.00,
         100.00, 10.00, 110.00, DATE '2031-03-05', 'Africa/Cairo', 'ACCOUNT_DELETED', at, 'NOT_APPLICABLE',
         at - interval '5 minutes');
 INSERT INTO booking.booking_history (id, booking_id, sequence, occurred_at, entry_kind, from_status, to_status,
                                      terminal_reason, actor_type, actor_id, correlation_id)
 VALUES ('5afe0000-0000-4000-8000-000000000492', bid, 1, at - interval '5 minutes', 'STATUS_TRANSITION', NULL, 'PENDING',
         NULL, 'CUSTOMER', uid, gen_random_uuid()),
        (cancelled, bid, 2, at, 'STATUS_TRANSITION', 'PENDING', 'CANCELLED', 'ACCOUNT_DELETED', 'SYSTEM', NULL,
         correlation);
 INSERT INTO audit.audit_event (id, occurred_at, actor_type, actor_id, action, subject_type, subject_id, reason,
                                correlation_id, payload)
 VALUES (decided, at, 'ADMIN', adm, 'BOOKING_FEE_REFUND_DECIDED', 'USER', uid, 'Canonical Booking Fee policy',
         correlation, jsonb_build_object('bookingId', bid, 'treatment', 'NOT_APPLICABLE', 'amount', 0));
 INSERT INTO loyalty.booking_fee_refund (id, booking_id, treatment, amount, terminal_reason, occurred_at, user_id,
                                         booking_history_id, fee_snapshot, decision_at, correlation_id, audit_event_id)
 VALUES ('5afe0000-0000-4000-8000-000000000496', bid, 'NOT_APPLICABLE', 0.00, 'ACCOUNT_DELETED', at, uid, cancelled,
         10.00, at, correlation, decided);
 INSERT INTO iam.account_anonymisation (id, user_id, admin_id, reason, performed_at)
 VALUES ('5afe0000-0000-4000-8000-000000000497', uid, adm, 'Upgrade seed: account deleted', at);
 UPDATE iam.user_account
    SET anonymised_at = at, full_name = '', email = '', password_hash = '', phone_e164 = 'anonymised:' || id
  WHERE id = uid;
END;
$seed_v1_1_49$;
