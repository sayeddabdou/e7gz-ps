package ps.e7gz.notification.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import ps.e7gz.common.codes.NotificationRecipientType;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.OutboxEvent;
import ps.e7gz.messaging.api.PermanentDeliveryFailure;
import ps.e7gz.notification.api.NotificationRequest;
import ps.e7gz.notification.api.NotifiedTournaments.NotifiedTournament;

/**
 * Which tournament notifications an integration event creates (Spec v5 sections 52.2 and 52.5, FR-NTF-02, FR-NTF-09;
 * E7-89, PO decisions 27 Nov 2026). The ONE place they are decided; {@link TournamentNotificationConsumer} delivers them.
 *
 * <table>
 *   <caption>Who is told what</caption>
 *   <tr><th>Event</th><th>Recipients</th><th>Code</th></tr>
 *   <tr><td>TournamentRequested</td><td>Venue</td><td>VENUE_NEW_TOURNAMENT_REQUEST</td></tr>
 *   <tr><td>TournamentApproved / Rejected</td><td>Creator</td><td>TOURNAMENT_REQUEST_APPROVED / _REJECTED</td></tr>
 *   <tr><td>TournamentJoined</td><td>the joining player</td><td>TOURNAMENT_JOINED</td></tr>
 *   <tr><td>TournamentConfirmed (the checkpoint)</td><td>Creator, players, Venue</td>
 *       <td>TOURNAMENT_MINIMUM_REACHED</td></tr>
 *   <tr><td>TournamentResourceAvailabilityChanged</td><td>Creator, players</td>
 *       <td>TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED</td></tr>
 *   <tr><td>TournamentCancelled</td><td>Creator, players; the Venue</td><td>by reason, below; TOURNAMENT_CANCELLED</td></tr>
 * </table>
 *
 * <p>A cancellation's customer code: the approval timeout is {@code TOURNAMENT_APPROVAL_EXPIRED}; the checkpoint minimum
 * {@code TOURNAMENT_CHECKPOINT_CANCELLED}; an ACTIVE Tournament's last Resource lost to an outage or an Owner Review
 * {@code TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES} (Spec v5 section 37.12); every other reason
 * {@code TOURNAMENT_CANCELLED}, with {@code terminalReason} and {@code previousStatus} in the params so the app shows the
 * cause - a Venue Account disable carries no Venue blame (section 37.7). The Venue is told {@code TOURNAMENT_CANCELLED}
 * except for its own cancellation or termination, the approval timeout and an account disable (the booking rules'
 * precedent: never its own action, its silence or a disable).
 *
 * <p>"Players" are {@link NotifiedTournament#players()}; recipients are de-duplicated, so a Creator who plays is told
 * once. A code sent to customers and the Venue carries {@code variant=VENUE} on the Venue's copy (its Dashboard wording,
 * {@link NotificationTemplates}). Params are machine values only (ADR-021).
 */
final class TournamentNotificationRules {

    static final String NEW_REQUEST = "VENUE_NEW_TOURNAMENT_REQUEST";
    static final String APPROVED = "TOURNAMENT_REQUEST_APPROVED";
    static final String REJECTED = "TOURNAMENT_REQUEST_REJECTED";
    static final String JOINED = "TOURNAMENT_JOINED";
    static final String MINIMUM_REACHED = "TOURNAMENT_MINIMUM_REACHED";
    static final String RESOURCE_AVAILABILITY_CHANGED = "TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED";
    static final String APPROVAL_EXPIRED = "TOURNAMENT_APPROVAL_EXPIRED";
    static final String CHECKPOINT_CANCELLED = "TOURNAMENT_CHECKPOINT_CANCELLED";
    static final String NO_OPERATIONAL_RESOURCES = "TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES";
    static final String CANCELLED = "TOURNAMENT_CANCELLED";

    /** The Venue's copy of a code customers get too (NotificationTemplates' {@code variant} param). */
    static final String VENUE_VARIANT = "VENUE";

    private static final Set<String> VENUE_NOT_TOLD = Set.of("VENUE_CANCELLED", "TOURNAMENT_OPERATIONAL_TERMINATION",
            "VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME", "VENUE_ACCOUNT_DISABLED");
    private static final Set<String> RESOURCE_LOSS = Set.of("RESOURCE_EMERGENCY_OUTAGE",
            "RESOURCE_OWNER_REVIEW_REQUIRED");

    private static final Set<String> EVENT_TYPES = Set.of(IntegrationEvents.TOURNAMENT_REQUESTED,
            IntegrationEvents.TOURNAMENT_APPROVED, IntegrationEvents.TOURNAMENT_REJECTED,
            IntegrationEvents.TOURNAMENT_JOINED, IntegrationEvents.TOURNAMENT_CONFIRMED,
            IntegrationEvents.TOURNAMENT_CANCELLED, IntegrationEvents.TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED);

    private TournamentNotificationRules() {
    }

    static Set<String> eventTypes() {
        return EVENT_TYPES;
    }

    /**
     * @param tournament the Tournament as it is now; needed by every event that tells its players
     */
    static List<NotificationRequest> planFor(OutboxEvent event, Optional<NotifiedTournament> tournament) {
        UUID id = event.uuid("tournamentId");
        UUID venue = event.uuid("venueId");
        return switch (event.eventType()) {
            // delivered late (a retry, or events written before E7-89): a request no longer pending asks for nothing
            case IntegrationEvents.TOURNAMENT_REQUESTED -> tournament
                    .filter(t -> t.status() == TournamentStatus.PENDING_VENUE_APPROVAL)
                    .map(t -> List.of(toVenue(NEW_REQUEST, venue, id, Map.of()))).orElse(List.of());
            case IntegrationEvents.TOURNAMENT_APPROVED ->
                    List.of(toCustomer(APPROVED, event.uuid("recipientId"), id, Map.of()));
            case IntegrationEvents.TOURNAMENT_REJECTED ->
                    List.of(toCustomer(REJECTED, event.uuid("recipientId"), id, Map.of()));
            case IntegrationEvents.TOURNAMENT_JOINED -> List.of(toCustomer(JOINED, event.uuid("userId"), id, Map.of()));
            case IntegrationEvents.TOURNAMENT_CONFIRMED -> {
                List<NotificationRequest> sends = toPeople(MINIMUM_REACHED, require(event, tournament), Map.of());
                sends.add(toVenue(MINIMUM_REACHED, venue, id, Map.of(NotificationTemplates.VARIANT, VENUE_VARIANT)));
                yield sends;
            }
            case IntegrationEvents.TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED -> {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("resourceId", event.text("resourceId"));
                params.put("removalCause", event.text("removalCause"));
                yield toPeople(RESOURCE_AVAILABILITY_CHANGED, require(event, tournament), params);
            }
            case IntegrationEvents.TOURNAMENT_CANCELLED -> cancelled(event, require(event, tournament));
            default -> throw new PermanentDeliveryFailure("No tournament notification rule for " + event.eventType());
        };
    }

    private static List<NotificationRequest> cancelled(OutboxEvent event, NotifiedTournament tournament) {
        String reason = event.text("terminalReason");
        // a TournamentCancelled written before E7-89 has no previousStatus: delivered with the plain code
        String previous = event.payload().path("previousStatus").isTextual()
                ? event.payload().path("previousStatus").asText() : null;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("terminalReason", reason);
        if (previous != null) {
            params.put("previousStatus", previous);
        }
        if ("VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME".equals(reason)) {
            return toPeople(APPROVAL_EXPIRED, tournament, params);
        }
        String code = "MINIMUM_PARTICIPANTS_NOT_REACHED".equals(reason) ? CHECKPOINT_CANCELLED
                : "ACTIVE".equals(previous) && RESOURCE_LOSS.contains(reason) ? NO_OPERATIONAL_RESOURCES
                : CANCELLED;
        List<NotificationRequest> sends = toPeople(code, tournament, params);
        if (!VENUE_NOT_TOLD.contains(reason)) {
            Map<String, Object> venueParams = new LinkedHashMap<>(params);
            venueParams.put(NotificationTemplates.VARIANT, VENUE_VARIANT);
            sends.add(toVenue(CANCELLED, tournament.venueId(), tournament.tournamentId(), venueParams));
        }
        return sends;
    }

    /** The Creator, then the players, each once. */
    private static List<NotificationRequest> toPeople(String code, NotifiedTournament tournament,
                                                      Map<String, Object> params) {
        Set<UUID> people = new LinkedHashSet<>();
        if (tournament.creatorUserId() != null) {
            people.add(tournament.creatorUserId());
        }
        people.addAll(tournament.players());
        List<NotificationRequest> sends = new ArrayList<>();
        for (UUID person : people) {
            sends.add(toCustomer(code, person, tournament.tournamentId(), params));
        }
        return sends;
    }

    private static NotifiedTournament require(OutboxEvent event, Optional<NotifiedTournament> tournament) {
        return tournament.orElseThrow(() -> new PermanentDeliveryFailure(
                event.eventType() + " for Tournament " + event.aggregateId() + ", which does not exist"));
    }

    private static NotificationRequest toCustomer(String code, UUID customer, UUID tournamentId,
                                                  Map<String, Object> params) {
        return NotificationRequest.aboutTournament(code, NotificationRecipientType.CUSTOMER, customer, tournamentId,
                params);
    }

    private static NotificationRequest toVenue(String code, UUID venue, UUID tournamentId,
                                               Map<String, Object> params) {
        return NotificationRequest.aboutTournament(code, NotificationRecipientType.VENUE, venue, tournamentId,
                params);
    }
}
