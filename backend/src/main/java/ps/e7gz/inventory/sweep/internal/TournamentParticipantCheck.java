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
 * The Tournament Participant invariant (FR-TRN-13, FR-TRN-26, ADR-023, PCR-001; arch 11 section 5.4; E7-100), in its
 * three parts: a deleted account still holding a place as {@code INELIGIBLE/BAN}; a cause on a participant who is not
 * INELIGIBLE, or none on one who is; more places occupied - joined, or kept for a banned player - than the capacity.
 * The places are counted here, not by {@code tournament.capacity_occupied_count}, which answers inside a command only.
 * A tournament that is over is left out of the first and the last: its participants can no longer change.
 */
@Component
class TournamentParticipantCheck implements InvariantCheck {

    static final String INVARIANT = "FR_TRN_26_PARTICIPANT_CAUSE_OR_CAPACITY";

    static final String BROKEN = """
            SELECT t.id AS tournament_id, 'DELETED_ACCOUNT_HOLDS_PLACE' AS defect, count(*)::text AS found
              FROM tournament.tournament t
              JOIN tournament.tournament_participant p ON p.tournament_id = t.id
              JOIN iam.user_account u ON u.id = p.user_id
             WHERE u.anonymised_at IS NOT NULL AND p.status = 'INELIGIBLE' AND p.ineligible_reason = 'BAN'
               AND t.status NOT IN ('COMPLETED', 'REJECTED', 'CANCELLED')
             GROUP BY t.id
            UNION ALL
            SELECT p.tournament_id, 'INVALID_CAUSE_SHAPE', count(*)::text
              FROM tournament.tournament_participant p
             WHERE (p.status = 'INELIGIBLE') <> (p.ineligible_reason IS NOT NULL)
                OR p.ineligible_reason NOT IN ('BAN', 'ACCOUNT_DELETED')
             GROUP BY p.tournament_id
            UNION ALL
            SELECT t.id, 'OVER_CAPACITY', count(*)::text
              FROM tournament.tournament t
              JOIN tournament.tournament_participant p ON p.tournament_id = t.id
             WHERE t.status NOT IN ('COMPLETED', 'REJECTED', 'CANCELLED')
               AND (p.status = 'JOINED' OR (p.status = 'INELIGIBLE' AND p.ineligible_reason = 'BAN'))
             GROUP BY t.id, t.capacity
            HAVING count(*) > t.capacity
             ORDER BY 1, 2""";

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
        return snapshot.sql(BROKEN).query((rs, row) -> new InvariantViolation(INVARIANT, severity(), "TOURNAMENT",
                rs.getObject("tournament_id", UUID.class),
                Map.of("defect", rs.getString("defect"), "count", rs.getString("found")))).list();
    }
}
