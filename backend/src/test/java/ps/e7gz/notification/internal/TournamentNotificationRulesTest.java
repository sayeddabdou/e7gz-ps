package ps.e7gz.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.codes.NotificationRecipientType;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.OutboxEvent;
import ps.e7gz.messaging.api.PermanentDeliveryFailure;
import ps.e7gz.notification.api.NotificationRequest;
import ps.e7gz.notification.api.NotifiedTournaments.NotifiedTournament;
import ps.e7gz.notification.internal.NotificationTemplates.Language;

/**
 * E7-89: who is told what about a Tournament (Spec v5 sections 52.2, 52.5; PO decisions 27 Nov 2026) - the table of
 * {@code E7-89-DESIGN.md}, row by row.
 */
class TournamentNotificationRulesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID TOURNAMENT = UUID.randomUUID();
    private static final UUID VENUE = UUID.randomUUID();
    private static final UUID CREATOR = UUID.randomUUID();
    private static final UUID P1 = UUID.randomUUID();
    private static final UUID P2 = UUID.randomUUID();

    @Test
    void aRequestTellsTheVenue() {
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_REQUESTED, Map.of("creatorUserId", CREATOR.toString()),
                pending()))).containsExactly("VENUE:" + VENUE + ":VENUE_NEW_TOURNAMENT_REQUEST");
    }

    /** Final review I1: a request delivered after it was answered, cancelled or expired asks the Venue for nothing. */
    @Test
    void aRequestNoLongerPendingWhenDeliveredTellsNoOne() {
        assertThat(plan(IntegrationEvents.TOURNAMENT_REQUESTED, Map.of(), playerHosted(List.of()))).isEmpty();
        assertThat(plan(IntegrationEvents.TOURNAMENT_REQUESTED, Map.of(), null)).isEmpty();
    }

    /**
     * Final review I1: a TournamentCancelled written before E7-89 has no {@code previousStatus}; it is still delivered,
     * with the plain code, never dead-lettered.
     */
    @Test
    void aCancellationWrittenBeforeE789IsStillDelivered() {
        Map<String, Object> old = new LinkedHashMap<>();
        old.put("terminalReason", "RESOURCE_EMERGENCY_OUTAGE");
        old.put("actorType", "SYSTEM");
        List<NotificationRequest> plan = plan(IntegrationEvents.TOURNAMENT_CANCELLED, old, playerHosted(List.of(P1)));

        assertThat(sends(plan)).containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED",
                "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED", "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
        assertThat(plan.getFirst().params()).containsEntry("terminalReason", "RESOURCE_EMERGENCY_OUTAGE")
                .doesNotContainKey("previousStatus");
    }

    @Test
    void approvalAndRejectionTellTheCreator() {
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_APPROVED, creatorPayload(), playerHosted(List.of()))))
                .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_REQUEST_APPROVED");
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_REJECTED, creatorPayload(), playerHosted(List.of()))))
                .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_REQUEST_REJECTED");
    }

    @Test
    void aJoinTellsTheJoiningPlayerOnly() {
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_JOINED, Map.of("userId", P1.toString()),
                playerHosted(List.of(P1, P2))))).containsExactly("CUSTOMER:" + P1 + ":TOURNAMENT_JOINED");
    }

    @Test
    void theCheckpointConfirmationTellsCreatorPlayersAndVenueMinimumReached() {
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_CONFIRMED, Map.of(), playerHosted(List.of(P1, P2)))))
                .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_MINIMUM_REACHED",
                        "CUSTOMER:" + P1 + ":TOURNAMENT_MINIMUM_REACHED",
                        "CUSTOMER:" + P2 + ":TOURNAMENT_MINIMUM_REACHED",
                        "VENUE:" + VENUE + ":TOURNAMENT_MINIMUM_REACHED");
    }

    @Test
    void aLostResourceTellsCreatorAndPlayers() {
        List<NotificationRequest> plan = plan(IntegrationEvents.TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED,
                Map.of("resourceId", "r1", "removalCause", "RESOURCE_EMERGENCY_OUTAGE"), playerHosted(List.of(P1)));

        assertThat(sends(plan)).containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED",
                "CUSTOMER:" + P1 + ":TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED");
        assertThat(plan.getFirst().params()).containsEntry("resourceId", "r1")
                .containsEntry("removalCause", "RESOURCE_EMERGENCY_OUTAGE");
    }

    @Test
    void anApprovalTimeoutTellsTheCreatorApprovalExpiredAndNotTheVenue() {
        assertThat(sends(cancelled("VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME", "PENDING_VENUE_APPROVAL", "SYSTEM",
                playerHosted(List.of())))).containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_APPROVAL_EXPIRED");
    }

    /** Spec v5 section 37.7: no Venue blame and no Venue notice; the app reads the reason from the params. */
    @Test
    void anAccountDisableTellsTheCreatorCancelledWithItsReasonAndNotTheVenue() {
        List<NotificationRequest> plan = cancelled("VENUE_ACCOUNT_DISABLED", "PENDING_VENUE_APPROVAL", "SYSTEM",
                playerHosted(List.of()));

        assertThat(sends(plan)).containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED");
        assertThat(plan.getFirst().params()).containsEntry("terminalReason", "VENUE_ACCOUNT_DISABLED")
                .containsEntry("previousStatus", "PENDING_VENUE_APPROVAL");
    }

    @Test
    void theMinimumNotReachedIsACheckpointCancellationAndTheVenueIsToldCancelled() {
        assertThat(sends(cancelled("MINIMUM_PARTICIPANTS_NOT_REACHED", "WAITING_FOR_PLAYERS", "SYSTEM",
                playerHosted(List.of(P1))))).containsExactly(
                "CUSTOMER:" + CREATOR + ":TOURNAMENT_CHECKPOINT_CANCELLED",
                "CUSTOMER:" + P1 + ":TOURNAMENT_CHECKPOINT_CANCELLED",
                "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
    }

    /** Spec v5 section 37.12: an ACTIVE Tournament with no operational Resource left. */
    @Test
    void anActiveTournamentLosingItsLastResourceIsNoOperationalResources() {
        for (String reason : List.of("RESOURCE_EMERGENCY_OUTAGE", "RESOURCE_OWNER_REVIEW_REQUIRED")) {
            assertThat(sends(cancelled(reason, "ACTIVE", "SYSTEM", playerHosted(List.of(P1))))).as(reason)
                    .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES",
                            "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES",
                            "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
        }
    }

    @Test
    void aResourceLossBeforeTheStartIsAPlainCancellation() {
        assertThat(sends(cancelled("RESOURCE_EMERGENCY_OUTAGE", "CONFIRMED", "SYSTEM", playerHosted(List.of(P1)))))
                .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED",
                        "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED", "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
    }

    /** The Venue is not told of its own cancellation or termination. */
    @Test
    void theVenuesOwnCancellationTellsThePlayersOnly() {
        for (String reason : List.of("VENUE_CANCELLED", "TOURNAMENT_OPERATIONAL_TERMINATION")) {
            assertThat(sends(cancelled(reason, "CONFIRMED", "VENUE", playerHosted(List.of(P1))))).as(reason)
                    .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED",
                            "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED");
        }
    }

    @Test
    void theCreatorsAndTheAdminsCancellationTellTheVenueToo() {
        assertThat(sends(cancelled("CREATOR_CANCELLED", "WAITING_FOR_PLAYERS", "CUSTOMER",
                playerHosted(List.of(P1))))).containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED",
                "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED", "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
        assertThat(sends(cancelled("ADMIN_CANCELLED", "ACTIVE", "ADMIN", playerHosted(List.of()))))
                .containsExactly("CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED",
                        "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
    }

    /** Review Focus 2: a Creator who plays is one recipient. */
    @Test
    void creatorWhoPlaysIsToldOnce() {
        assertThat(sends(cancelled("ADMIN_CANCELLED", "WAITING_FOR_PLAYERS", "ADMIN",
                playerHosted(List.of(CREATOR, P1))))).containsExactly(
                "CUSTOMER:" + CREATOR + ":TOURNAMENT_CANCELLED", "CUSTOMER:" + P1 + ":TOURNAMENT_CANCELLED",
                "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
    }

    /** Review Focus 3: no Creator, still the players and the Venue. */
    @Test
    void venueHostedCancellationTellsPlayersAndVenue() {
        NotifiedTournament venueHosted = new NotifiedTournament(TOURNAMENT, VENUE, null, false,
                TournamentStatus.CANCELLED, null, List.of(P1, P2));

        assertThat(sends(cancelled("MINIMUM_PARTICIPANTS_NOT_REACHED", "WAITING_FOR_PLAYERS", "SYSTEM",
                venueHosted))).containsExactly("CUSTOMER:" + P1 + ":TOURNAMENT_CHECKPOINT_CANCELLED",
                "CUSTOMER:" + P2 + ":TOURNAMENT_CHECKPOINT_CANCELLED", "VENUE:" + VENUE + ":TOURNAMENT_CANCELLED");
        assertThat(sends(plan(IntegrationEvents.TOURNAMENT_CONFIRMED, Map.of(), venueHosted))).containsExactly(
                "CUSTOMER:" + P1 + ":TOURNAMENT_MINIMUM_REACHED", "CUSTOMER:" + P2 + ":TOURNAMENT_MINIMUM_REACHED",
                "VENUE:" + VENUE + ":TOURNAMENT_MINIMUM_REACHED");
    }

    @Test
    void everyRequestIsAboutTheTournament() {
        assertThat(cancelled("ADMIN_CANCELLED", "ACTIVE", "ADMIN", playerHosted(List.of(P1))))
                .allSatisfy(send -> assertThat(send.tournamentId()).isEqualTo(TOURNAMENT));
    }

    @Test
    void anUnknownEventOrAMissingTournamentIsADefect() {
        assertThatThrownBy(() -> plan("SomethingElse", Map.of(), null)).isInstanceOf(PermanentDeliveryFailure.class);
        assertThatThrownBy(() -> cancelled("ADMIN_CANCELLED", "ACTIVE", "ADMIN", null))
                .isInstanceOf(PermanentDeliveryFailure.class);
    }

    @Test
    void itSubscribesToEveryTournamentEvent() {
        assertThat(TournamentNotificationRules.eventTypes()).containsExactlyInAnyOrder(
                IntegrationEvents.TOURNAMENT_REQUESTED, IntegrationEvents.TOURNAMENT_APPROVED,
                IntegrationEvents.TOURNAMENT_REJECTED, IntegrationEvents.TOURNAMENT_JOINED,
                IntegrationEvents.TOURNAMENT_CONFIRMED, IntegrationEvents.TOURNAMENT_CANCELLED,
                IntegrationEvents.TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED);
    }

    /** E7-43 / E7-44 carry-forwards: English push copy for every code sent, Arabic too for every Venue push. */
    @Test
    void everyCodeSentHasEnglishCopyAndEveryVenuePushArabicToo() {
        Map<Language, Properties> templates = new NotificationTemplates().all();
        List<String> english = List.of("TOURNAMENT_JOINED", "TOURNAMENT_REQUEST_APPROVED", "TOURNAMENT_REQUEST_REJECTED",
                "TOURNAMENT_APPROVAL_EXPIRED", "TOURNAMENT_CHECKPOINT_CANCELLED", "TOURNAMENT_MINIMUM_REACHED",
                "TOURNAMENT_CANCELLED", "TOURNAMENT_RESOURCE_AVAILABILITY_CHANGED",
                "TOURNAMENT_CANCELLED_NO_OPERATIONAL_RESOURCES");
        List<String> venue = List.of("VENUE_NEW_TOURNAMENT_REQUEST", "VENUE_TOURNAMENT_APPROVAL_EXPIRING",
                "TOURNAMENT_MINIMUM_REACHED.VENUE", "TOURNAMENT_CANCELLED.VENUE");
        for (String key : english) {
            assertCopy(templates.get(Language.EN), key);
        }
        for (String key : venue) {
            assertCopy(templates.get(Language.EN), key);
            assertCopy(templates.get(Language.AR), key);
        }
    }

    private static void assertCopy(Properties language, String key) {
        assertThat(language.getProperty(key + ".push.title")).as(key + ".push.title").isNotBlank();
        assertThat(language.getProperty(key + ".push.body")).as(key + ".push.body").isNotBlank();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static NotifiedTournament pending() {
        return new NotifiedTournament(TOURNAMENT, VENUE, CREATOR, true, TournamentStatus.PENDING_VENUE_APPROVAL,
                Instant.parse("2026-12-01T10:00:00Z"), List.of());
    }

    private static NotifiedTournament playerHosted(List<UUID> players) {
        return new NotifiedTournament(TOURNAMENT, VENUE, CREATOR, true, TournamentStatus.WAITING_FOR_PLAYERS,
                Instant.parse("2026-12-01T10:00:00Z"), players);
    }

    private static Map<String, Object> creatorPayload() {
        return Map.of("recipientType", "CUSTOMER", "recipientId", CREATOR.toString());
    }

    private static List<NotificationRequest> cancelled(String reason, String previousStatus, String actor,
                                                       NotifiedTournament tournament) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("terminalReason", reason);
        payload.put("previousStatus", previousStatus);
        payload.put("actorType", actor);
        return plan(IntegrationEvents.TOURNAMENT_CANCELLED, payload, tournament);
    }

    private static List<NotificationRequest> plan(String type, Map<String, Object> extra,
                                                  NotifiedTournament tournament) {
        Map<String, Object> payload = new LinkedHashMap<>(extra);
        payload.put("tournamentId", TOURNAMENT.toString());
        payload.put("venueId", VENUE.toString());
        OutboxEvent event = new OutboxEvent(1L, type, "TOURNAMENT", TOURNAMENT, JSON.valueToTree(payload),
                UUID.randomUUID(), Instant.parse("2026-11-27T10:00:00Z"), 0);
        return TournamentNotificationRules.planFor(event, Optional.ofNullable(tournament));
    }

    private static List<String> sends(List<NotificationRequest> plan) {
        return plan.stream().map(r -> (r.recipientType() == NotificationRecipientType.VENUE ? "VENUE" : "CUSTOMER")
                + ":" + r.recipientId() + ":" + r.code()).toList();
    }
}
