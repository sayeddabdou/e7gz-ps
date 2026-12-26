package ps.e7gz.inventory.sweep.internal;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.inventory.sweep.api.InvariantCheck;
import ps.e7gz.inventory.sweep.api.InvariantSeverity;
import ps.e7gz.inventory.sweep.api.InvariantViolation;

/**
 * NFR-05 "trust projection diverges from replay" (arch 11 sections 4 and 5.4; E7-100): a customer whose stored
 * projection is not what the database's own full replay of the Trust Events gives ({@code trust.replay_state}). The
 * database already refuses such a commit ({@code trust.assert_projection_replay}); this nightly check is the
 * independent backstop. It names the fields that differ, never repairs one.
 */
@Component
class TrustReplayCheck implements InvariantCheck {

    static final String INVARIANT = "NFR_05_TRUST_PROJECTION_DIVERGED";

    static final String DIVERGED = """
            SELECT user_id, concat_ws(',',
                       CASE WHEN p.last_effective_at IS DISTINCT FROM r.last_effective_at THEN 'last_effective_at' END,
                       CASE WHEN p.last_event_sequence IS DISTINCT FROM r.last_event_sequence
                            THEN 'last_event_sequence' END,
                       CASE WHEN p.consecutive_no_shows IS DISTINCT FROM r.consecutive_no_shows
                            THEN 'consecutive_no_shows' END,
                       CASE WHEN p.penalty_stage IS DISTINCT FROM r.penalty_stage THEN 'penalty_stage' END,
                       CASE WHEN p.current_threshold IS DISTINCT FROM r.current_threshold
                            THEN 'current_threshold' END,
                       CASE WHEN p.completed_attended_count IS DISTINCT FROM r.completed_attended_count
                            THEN 'completed_attended_count' END,
                       CASE WHEN p.vp_qualification IS DISTINCT FROM r.vp_qualification
                            THEN 'vp_qualification' END) AS fields
              FROM trust.trust_projection p
             CROSS JOIN LATERAL trust.replay_state(p.user_id) r
             WHERE (p.last_effective_at, p.last_event_sequence, p.consecutive_no_shows, p.penalty_stage,
                    p.current_threshold, p.completed_attended_count, p.vp_qualification::text)
                   IS DISTINCT FROM
                   (r.last_effective_at, r.last_event_sequence, r.consecutive_no_shows, r.penalty_stage,
                    r.current_threshold, r.completed_attended_count, r.vp_qualification)
             ORDER BY user_id""";

    @Override
    public String invariant() {
        return INVARIANT;
    }

    @Override
    public InvariantSeverity severity() {
        return InvariantSeverity.SEV_1;
    }

    @Override
    public List<InvariantViolation> detect(JdbcClient snapshot) {
        return snapshot.sql(DIVERGED).query((rs, row) -> new InvariantViolation(INVARIANT, severity(), "USER",
                rs.getObject("user_id", UUID.class), Map.of("fields", rs.getString("fields")))).list();
    }
}
