package ps.e7gz.notification.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ps.e7gz.common.codes.NotificationRecipientType;
import ps.e7gz.common.codes.TournamentStatus;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.notification.api.NotificationRequest;
import ps.e7gz.notification.api.NotifiedTournaments;
import ps.e7gz.notification.api.NotifiedTournaments.NotifiedTournament;
import ps.e7gz.scheduling.api.CommandJobHandler;
import ps.e7gz.scheduling.api.JobOutcome;
import ps.e7gz.scheduling.api.ScheduledJob;

/**
 * {@code VENUE_TOURNAMENT_APPROVAL_EXPIRING} (Spec v5 section 52.5 "Tournament Approval Request Expiring", FR-NTF-09;
 * E7-89): the Venue is told 3 minutes before {@code approvalExpiresAt}, as for a booking request (PO decision 12 Oct
 * 2026). Scheduled by {@link TournamentNotificationConsumer} on {@code TournamentRequested}. Tournament timers never
 * pause, so the deadline never moves; the job supersedes itself once the request is no longer pending - approved,
 * rejected, cancelled, expired - or the deadline has come (no warning after the fact). Decided from the stored
 * Tournament and the command instant, never from when the worker ran (arch 08 section 2.2).
 */
@Component
@Profile("worker")
class VenueTournamentApprovalExpiringHandler implements CommandJobHandler {

    static final String TYPE = "VENUE_TOURNAMENT_APPROVAL_EXPIRING";
    static final String CODE = "VENUE_TOURNAMENT_APPROVAL_EXPIRING";
    static final String SUBJECT = "TOURNAMENT";
    static final Duration LEAD = Duration.ofMinutes(3);

    enum Decision {
        SEND, NOT_YET, SUPERSEDED
    }

    private final NotifiedTournaments tournaments;
    private final NotificationService notifications;

    VenueTournamentApprovalExpiringHandler(NotifiedTournaments tournaments, NotificationService notifications) {
        this.tournaments = tournaments;
        this.notifications = notifications;
    }

    static Decision decide(Optional<NotifiedTournament> tournament, Instant now) {
        if (tournament.isEmpty() || tournament.get().status() != TournamentStatus.PENDING_VENUE_APPROVAL
                || !now.isBefore(tournament.get().approvalExpiresAt())) {
            return Decision.SUPERSEDED;
        }
        return now.isBefore(tournament.get().approvalExpiresAt().minus(LEAD)) ? Decision.NOT_YET : Decision.SEND;
    }

    @Override
    public String type() {
        return TYPE;
    }

    /** Ending a request the Venue already received, not new marketplace activity (ADR-022). */
    @Override
    public EligibilityCategory eligibilityCategory() {
        return EligibilityCategory.B_EXISTING_COMMITMENT_OPERATIONAL;
    }

    /** The Tournament's lock, as the Venue's answer and T7 take it, so it reads the request's state settled. */
    @Override
    public LockSet lockSet(ScheduledJob job) {
        return LockSet.builder().tournaments(job.subjectId()).build();
    }

    @Override
    public JobOutcome fire(CommandContext context, ScheduledJob job) {
        Optional<NotifiedTournament> tournament = tournaments.find(context, job.subjectId());
        return switch (decide(tournament, context.commandNow())) {
            case SUPERSEDED -> JobOutcome.superseded("no longer pending, or its deadline has come");
            case NOT_YET -> JobOutcome.rescheduleAt(tournament.orElseThrow().approvalExpiresAt().minus(LEAD));
            case SEND -> {
                NotifiedTournament t = tournament.orElseThrow();
                notifications.notifyOnce(context, TournamentNotificationConsumer.id(job.idempotencyKey(), CODE,
                        t.venueId()), NotificationRequest.aboutTournament(CODE, NotificationRecipientType.VENUE,
                        t.venueId(), t.tournamentId(), Map.of()));
                yield JobOutcome.done();
            }
        };
    }
}
