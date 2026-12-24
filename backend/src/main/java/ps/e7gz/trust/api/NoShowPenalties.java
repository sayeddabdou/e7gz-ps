package ps.e7gz.trust.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import ps.e7gz.common.codes.BanConsequenceType;
import ps.e7gz.common.codes.BanInstanceStatus;

/**
 * Read-only: what each no-show did to its Customer's standing, for the Platform Admin's No-show Records (FR-ADM-07,
 * Product v5.0 section 51.7; E7-99).
 */
public interface NoShowPenalties {

    /**
     * Each of {@code customerByBooking} (booking id to its Customer) that has a canonical Trust outcome; others are
     * absent. The count and stage are the canonical replay's right after the booking's own position (FR-TRS-06), with
     * every later correction applied: a reversed no-show shows what stands without it.
     */
    Map<UUID, Penalty> of(Map<UUID, UUID> customerByBooking);

    /** @param result what the no-show caused, with its {@code ban}; both null when it caused none */
    record Penalty(int consecutiveCount, int penaltyStage, BanConsequenceType result, Ban ban) {
    }

    record Ban(UUID banId, BanInstanceStatus status, Instant activatedAt, Instant endsAt) {
    }
}
