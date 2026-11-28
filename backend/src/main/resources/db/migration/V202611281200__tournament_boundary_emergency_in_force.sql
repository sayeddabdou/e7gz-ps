-- =====================================================================================================
-- E7-90 / physical model v1.1.47 — an Emergency in force at the checkpoint or the start fails it (FR-TRN-15,
-- FR-TRN-16, FR-TRN-17; Product Owner decision F3, 27 Nov 2026). For Product Owner review.
--
-- Before: tournament.highest_current_cancellation_reason counted a Resource Emergency on an assigned room, or a Venue
-- Emergency, only when its declared period overlapped the Tournament's interval. An Emergency in force at the
-- checkpoint (startAt - 1h) but expected to end before startAt - or one AWAITING_CONFIRMATION at startAt, past its
-- expected end - was therefore no cause, while its selling block made tournament.assert_resources_operational refuse
-- the confirmation (FR-TRN-15: the checkpoint revalidates "no selling block"; FR-TRN-17 the same before the start). The
-- boundary could neither confirm nor cancel: the timer failed and was retried until the Emergency ended, against
-- FR-TRN-16 ("never remains in WAITING_FOR_PLAYERS after a failed mandatory checkpoint").
--
-- 1. tournament.highest_current_cancellation_reason: its V1 (v1.1.27) definition, plus - when it decides the
--    checkpoint (from WAITING_FOR_PLAYERS at or after checkpointAt) or the start (from CONFIRMED at or after startAt),
--    both evaluated as of that boundary - a Resource Emergency on an assigned room or a Venue Emergency in force at the
--    boundary counts whatever its declared period: the checkpoint or the start cancels with RESOURCE_EMERGENCY_OUTAGE
--    or EMERGENCY_CLOSURE by the frozen priority (FR-TRN-31). Every other evaluation - creation, approval, explicit
--    cancellations, an ACTIVE Tournament's remaining rooms - is unchanged: an Emergency still reaches a Tournament
--    only through its declared window there.
--
-- Unchanged on purpose: every table, column, constraint, index, trigger and grant; every other function. Rows already
-- stored are not touched: a Tournament already decided keeps its outcome; no backfill and no upgrade seed.
-- Grants: CREATE OR REPLACE keeps the function's grants; the security baseline grants it again after every migration.
-- Engine-lane function (Tournament, arch 03 module 9), for Product Owner review.
-- =====================================================================================================
CREATE OR REPLACE FUNCTION tournament.highest_current_cancellation_reason(
    p_tournament_id uuid,
    p_from_status text,
    p_at timestamptz
)
RETURNS text
LANGUAGE plpgsql
STABLE
AS $function$
DECLARE
    t tournament.tournament%ROWTYPE;
    v_creator_status text;
    v_has_owner_review boolean;
    v_has_resource_emergency boolean;
    v_has_venue_emergency boolean;
    v_remaining integer;
    v_eval_at timestamptz;
    v_at_boundary boolean := false;
BEGIN
    IF p_at IS NULL THEN RAISE EXCEPTION 'Cancellation resolver requires an explicit evaluation instant'; END IF;
    SELECT * INTO t FROM tournament.tournament WHERE id = p_tournament_id;
    IF NOT FOUND THEN RETURN NULL; END IF;

    -- A late worker must evaluate the cause set at the Product boundary, not at worker time.
    v_eval_at := p_at;
    IF p_from_status='PENDING_VENUE_APPROVAL' AND p_at >= t.approval_expires_at THEN
        v_eval_at := t.approval_expires_at;
    ELSIF p_from_status='WAITING_FOR_PLAYERS' AND p_at >= t.checkpoint_at THEN
        v_eval_at := t.checkpoint_at;
        v_at_boundary := true;
    ELSIF p_from_status='CONFIRMED' AND p_at >= t.start_at THEN
        v_eval_at := t.start_at;
        v_at_boundary := true;
    ELSIF p_from_status='ACTIVE' AND p_at >= t.end_at THEN
        v_eval_at := t.end_at;
    END IF;

    SELECT EXISTS (
        SELECT 1
          FROM tournament.tournament_resource tr
          JOIN operations.owner_review o ON o.resource_id = tr.resource_id
         WHERE tr.tournament_id = t.id
           AND o.entered_at <= v_eval_at
           AND (o.resolved_at IS NULL OR o.resolved_at > v_eval_at)
    ) INTO v_has_owner_review;

    SELECT EXISTS (
        SELECT 1
          FROM tournament.tournament_resource tr
          JOIN operations.emergency e ON e.resource_id = tr.resource_id AND e.scope = 'RESOURCE'
         WHERE tr.tournament_id = t.id
           AND e.declared_at <= v_eval_at
           AND (e.ended_at IS NULL OR e.ended_at > v_eval_at)
           AND (v_at_boundary OR tstzrange(t.start_at,t.end_at,'[)') && e.declared_period)
    ) INTO v_has_resource_emergency;

    SELECT EXISTS (
        SELECT 1 FROM operations.emergency e
         WHERE e.scope = 'VENUE'
           AND e.venue_id = t.venue_id
           AND e.declared_at <= v_eval_at
           AND (e.ended_at IS NULL OR e.ended_at > v_eval_at)
           AND (v_at_boundary OR tstzrange(t.start_at,t.end_at,'[)') && e.declared_period)
    ) INTO v_has_venue_emergency;

    IF p_from_status = 'ACTIVE' THEN
        SELECT COUNT(*)::integer INTO v_remaining
          FROM tournament.tournament_resource tr
         WHERE tr.tournament_id = t.id
           AND (tr.removed_at IS NULL OR tr.removed_at > v_eval_at)
           AND NOT EXISTS (
               SELECT 1 FROM operations.owner_review o
                WHERE o.resource_id = tr.resource_id
                  AND o.entered_at <= v_eval_at
                  AND (o.resolved_at IS NULL OR o.resolved_at > v_eval_at)
           )
           AND NOT EXISTS (
               SELECT 1 FROM operations.emergency e
                WHERE e.scope = 'RESOURCE'
                  AND e.resource_id = tr.resource_id
                  AND e.declared_at <= v_eval_at
                  AND (e.ended_at IS NULL OR e.ended_at > v_eval_at)
                  AND tstzrange(t.start_at,t.end_at,'[)') && e.declared_period
           );
        IF v_remaining > 0 THEN
            v_has_owner_review := false;
            v_has_resource_emergency := false;
        END IF;
    END IF;

    IF v_has_owner_review THEN RETURN 'RESOURCE_OWNER_REVIEW_REQUIRED'; END IF;
    IF v_has_resource_emergency THEN RETURN 'RESOURCE_EMERGENCY_OUTAGE'; END IF;
    IF v_has_venue_emergency THEN RETURN 'EMERGENCY_CLOSURE'; END IF;

    IF p_from_status = 'PENDING_VENUE_APPROVAL' AND EXISTS (
        SELECT 1 FROM iam.venue_account_restriction_interval r
         WHERE r.venue_id = t.venue_id
           AND r.disabled_at <= v_eval_at
           AND (r.reenabled_at IS NULL OR r.reenabled_at > v_eval_at)
    ) THEN
        RETURN 'VENUE_ACCOUNT_DISABLED';
    END IF;

    IF p_from_status = 'WAITING_FOR_PLAYERS'
       AND v_eval_at >= t.checkpoint_at
       AND tournament.active_participant_count(t.id, v_eval_at) < 8 THEN
        RETURN 'MINIMUM_PARTICIPANTS_NOT_REACHED';
    END IF;

    IF p_from_status IN ('PENDING_VENUE_APPROVAL','WAITING_FOR_PLAYERS') AND t.creator_user_id IS NOT NULL THEN
        SELECT v.to_status INTO v_creator_status
          FROM trust.verified_player_transition v
         WHERE v.user_id = t.creator_user_id
           AND v.occurred_at <= v_eval_at
         ORDER BY v.occurred_at DESC, v.id DESC
         LIMIT 1;
        IF v_creator_status = 'REVOKED' THEN
            RETURN 'CREATOR_VERIFIED_STATUS_REVOKED';
        END IF;
    END IF;

    RETURN NULL;
END;
$function$;

