package ps.e7gz.tournament.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ps.e7gz.common.codes.ActorType;
import ps.e7gz.common.codes.TournamentResourceRemovalCause;
import ps.e7gz.common.codes.TournamentTerminalReason;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.NewOutboxEvent;

/**
 * A Tournament's lifecycle events (E7-92; {@link IntegrationEvents#TOURNAMENT_APPROVED}): the Player Creator's answers,
 * and since E7-89 every Tournament's cancellation, a Join and the checkpoint's confirmation. One per transition, in the
 * transition's own command, so its correlation ID is the history row's. The payload carries what
 * {@code tournament.assert_rejection_notification_outbox} checks on a rejection - recipient, actor and history
 * sequence - and the same for the other outcomes, so E7-89 reads one shape. Never any text: E7-89 maps the event and
 * its reason to a notification code (Spec section 52).
 */
final class TournamentAnswerEvents {

    static final String RECIPIENT_CUSTOMER = "CUSTOMER";

    private TournamentAnswerEvents() {
    }

    static NewOutboxEvent approved(Tournaments.Current request, int historySequence) {
        return event(IntegrationEvents.TOURNAMENT_APPROVED, request, ActorType.VENUE, historySequence, null);
    }

    static NewOutboxEvent rejected(Tournaments.Current request, int historySequence) {
        return event(IntegrationEvents.TOURNAMENT_REJECTED, request, ActorType.VENUE, historySequence,
                TournamentTerminalReason.VENUE_REJECTED_TOURNAMENT);
    }

    /**
     * E7-93, E7-89: a Tournament CANCELLED by {@code actor} - the system at a boundary or in a cascade, its Creator, its
     * Venue or a Platform Admin - written by {@link Tournaments#cancelled} for every Tournament. {@code tournament} is
     * the row before the cancellation: its status is the {@code previousStatus}. A Venue-hosted one has no recipient.
     */
    static NewOutboxEvent cancelled(Tournaments.Current tournament, int historySequence,
                                    TournamentTerminalReason reason, ActorType actor) {
        Objects.requireNonNull(tournament, "tournament");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(reason, "reason");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournamentId", tournament.id().toString());
        payload.put("venueId", tournament.venueId().toString());
        if (tournament.playerHosted()) {
            payload.put("recipientType", RECIPIENT_CUSTOMER);
            payload.put("recipientId", tournament.creatorUserId().toString());
        }
        payload.put("actorType", actor.name());
        payload.put("historySequence", String.valueOf(historySequence));
        payload.put("startAt", tournament.startAt().toString());
        payload.put("endAt", tournament.endAt().toString());
        payload.put("terminalReason", reason.name());
        payload.put("previousStatus", tournament.status().name());
        payload.put("hostType", tournament.hostType().name());
        return new NewOutboxEvent(IntegrationEvents.TOURNAMENT_CANCELLED, Tournaments.SUBJECT_TYPE, tournament.id(),
                payload);
    }

    /** E7-89: {@code userId} joined {@code tournament} - a new participation or a re-join after leaving. */
    static NewOutboxEvent joined(Tournaments.Current tournament, UUID userId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournamentId", tournament.id().toString());
        payload.put("venueId", tournament.venueId().toString());
        payload.put("userId", Objects.requireNonNull(userId, "userId").toString());
        return new NewOutboxEvent(IntegrationEvents.TOURNAMENT_JOINED, Tournaments.SUBJECT_TYPE, tournament.id(),
                payload);
    }

    /** E7-89: the checkpoint confirmed {@code tournament} (the minimum was reached). */
    static NewOutboxEvent confirmed(Tournaments.Current tournament) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournamentId", tournament.id().toString());
        payload.put("venueId", tournament.venueId().toString());
        if (tournament.creatorUserId() != null) {
            payload.put("creatorUserId", tournament.creatorUserId().toString());
        }
        payload.put("startAt", tournament.startAt().toString());
        return new NewOutboxEvent(IntegrationEvents.TOURNAMENT_CONFIRMED, Tournaments.SUBJECT_TYPE, tournament.id(),
                payload);
    }

    /**
     * E7-94 (FR-TRN-27): an ACTIVE Tournament lost {@code resourceId} and goes on with {@code remaining}. One event for
     * the Tournament; E7-89 tells its Creator and current Participants.
     */
    static NewOutboxEvent resourceAvailabilityChanged(Tournaments.Current tournament, UUID resourceId,
                                                      TournamentResourceRemovalCause cause, List<UUID> remaining) {
        Objects.requireNonNull(tournament, "tournament");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournamentId", tournament.id().toString());
        payload.put("venueId", tournament.venueId().toString());
        if (tournament.creatorUserId() != null) {
            payload.put("creatorUserId", tournament.creatorUserId().toString());
        }
        payload.put("resourceId", Objects.requireNonNull(resourceId, "resourceId").toString());
        payload.put("removalCause", Objects.requireNonNull(cause, "cause").name());
        payload.put("remainingResourceIds", remaining.stream().map(UUID::toString).toList());
        return new NewOutboxEvent(IntegrationEvents.TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED,
                Tournaments.SUBJECT_TYPE, tournament.id(), payload);
    }

    private static NewOutboxEvent event(String type, Tournaments.Current request, ActorType actor,
                                        int historySequence, TournamentTerminalReason reason) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.creatorUserId(), "a Player-hosted request");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournamentId", request.id().toString());
        payload.put("venueId", request.venueId().toString());
        payload.put("recipientType", RECIPIENT_CUSTOMER);
        payload.put("recipientId", request.creatorUserId().toString());
        payload.put("actorType", actor.name());
        payload.put("historySequence", String.valueOf(historySequence));
        payload.put("startAt", request.startAt().toString());
        payload.put("endAt", request.endAt().toString());
        if (reason != null) {
            payload.put("terminalReason", reason.name());
        }
        return new NewOutboxEvent(type, Tournaments.SUBJECT_TYPE, request.id(), payload);
    }
}
