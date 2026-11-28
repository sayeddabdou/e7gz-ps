package ps.e7gz.notification.internal;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.messaging.api.IntegrationEvents;
import ps.e7gz.messaging.api.OutboxConsumer;
import ps.e7gz.messaging.api.OutboxEvent;
import ps.e7gz.notification.api.NotificationRequest;
import ps.e7gz.notification.api.NotifiedTournaments;
import ps.e7gz.notification.api.NotifiedTournaments.NotifiedTournament;
import ps.e7gz.scheduling.api.NewJob;
import ps.e7gz.scheduling.api.ScheduledJobs;

/**
 * Delivers {@link TournamentNotificationRules} after the event's own command committed (FR-NTF-12; E7-89). Exactly once:
 * each notification's id is derived from the event, the code and the recipient, so a redelivered event - every consumer
 * runs again - creates nothing ({@link NotificationService#notifyOnce}). The players are read when the event is
 * delivered ({@link NotifiedTournaments}): a cancellation leaves the participations as they were.
 *
 * <p>On {@code TournamentRequested} it also schedules the Venue's "Tournament Approval Request Expiring" reminder, due
 * 3 minutes before {@code approvalExpiresAt} ({@link VenueTournamentApprovalExpiringHandler}); the natural key keeps a
 * redelivered event to one job ({@link ScheduledJobs#schedule}). A request whose due time had already passed when it was
 * made gets none.
 */
@Component
@Profile("worker")
class TournamentNotificationConsumer implements OutboxConsumer {

    private final CommandRunner runner;
    private final NotificationService notifications;
    private final ScheduledJobs jobs;
    private final NotifiedTournaments tournaments;

    TournamentNotificationConsumer(CommandRunner runner, NotificationService notifications, ScheduledJobs jobs,
                                   NotifiedTournaments tournaments) {
        this.runner = runner;
        this.notifications = notifications;
        this.jobs = jobs;
        this.tournaments = tournaments;
    }

    @Override
    public Set<String> eventTypes() {
        return new HashSet<>(TournamentNotificationRules.eventTypes());
    }

    @Override
    public void handle(OutboxEvent event) {
        runner.run(new Deliver(event));
    }

    static UUID id(String origin, String code, UUID recipient) {
        return UUID.nameUUIDFromBytes(("E7-89 tournament notification|" + origin + "|" + code + "|" + recipient)
                .getBytes(StandardCharsets.UTF_8));
    }

    /** The event's notifications (and the reminder) in one transaction; it writes only its own rows. */
    private final class Deliver implements Command<Void> {

        private final OutboxEvent event;

        private Deliver(OutboxEvent event) {
            this.event = event;
        }

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.B_EXISTING_COMMITMENT_OPERATIONAL;
        }

        @Override
        public CommandScope scope() {
            return CommandScope.shared(LockSet.empty());
        }

        @Override
        public Void execute(CommandContext context) {
            Optional<NotifiedTournament> tournament = tournaments.find(context, event.uuid("tournamentId"));
            List<NotificationRequest> requests = TournamentNotificationRules.planFor(event, tournament);
            for (NotificationRequest request : requests) {
                notifications.notifyOnce(context, id("outbox:" + event.id(), request.code(), request.recipientId()),
                        request);
            }
            if (IntegrationEvents.TOURNAMENT_REQUESTED.equals(event.eventType())) {
                scheduleReminder(context);
            }
            return null;
        }

        private void scheduleReminder(CommandContext context) {
            UUID id = event.uuid("tournamentId");
            Instant due = Instant.parse(event.text("approvalExpiresAt"))
                    .minus(VenueTournamentApprovalExpiringHandler.LEAD);
            if (due.isAfter(event.occurredAt())) {
                jobs.schedule(context, NewJob.of(VenueTournamentApprovalExpiringHandler.TYPE,
                        VenueTournamentApprovalExpiringHandler.SUBJECT, id, due));
            }
        }
    }
}
