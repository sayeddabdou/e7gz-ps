package ps.e7gz.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static ps.e7gz.support.PostgresTestContainer.DATABASE;
import static ps.e7gz.support.PostgresTestContainer.MIGRATOR;
import static ps.e7gz.support.fixtures.Fixtures.aUser;
import static ps.e7gz.support.fixtures.Fixtures.aVenue;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.postgresql.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import ps.e7gz.common.codes.ReviewModerationAction;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.messaging.internal.OutboxDrain;
import ps.e7gz.notification.internal.email.EmailSender;
import ps.e7gz.notification.internal.push.LoggingPushSender;
import ps.e7gz.notification.internal.webpush.LoggingWebPushSender;
import ps.e7gz.review.internal.AdminReviews;
import ps.e7gz.review.internal.CustomerReviews;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.PostgresTestContainer;

/**
 * E7-102 - the author hears of each review moderation step by email too (FR-NTF-03, Spec v5 sections 49.9 and 52.3), from
 * the real review commands to the text handed to the mail server. The worker profile is off in tests, so the worker is
 * built here as that profile builds it, with the shipped copy.
 */
class ReviewEmailsIntegrationTest extends IntegrationTest {

    @Autowired
    CustomerReviews reviews;

    @Autowired
    AdminReviews moderation;

    @Autowired
    DataSource appDataSource;

    @Autowired
    ObjectMapper json;

    private record Mail(String to, String subject, String body) {
    }

    /**
     * Fails when a code has no email copy (DEAD_LETTER TEMPLATE_MISSING), has another code's, or its copy starts to carry
     * the admin's reason, which the author is never told (FR-REV-10, PO decision 2 Dec 2026).
     */
    @Test
    void eachModerationStepIsEmailedToTheAuthorAndNeverSaysTheAdminsReason() {
        String reason = "Reason-" + UUID.randomUUID();
        String address = UUID.randomUUID() + "@example.test";
        UUID author = aUser().verified().email(address).create().id();
        UUID venue = aVenue().create().id();
        UUID admin = anAdmin().create().id();
        try (CorrelationId.Scope ignored = CorrelationId.open(CorrelationId.generate())) {
            UUID removed = reviews.create(author, venue, 1, "Spam").id();
            moderation.moderate(admin, removed, ReviewModerationAction.HIDE, reason);
            moderation.moderate(admin, removed, ReviewModerationAction.REMOVE, reason);
            cooldownPassed(author);
            UUID again = reviews.create(author, venue, 4, "Trying again").id();      // PENDING_MODERATION (section 49.6)
            moderation.moderate(admin, again, ReviewModerationAction.APPROVE, reason);
        }

        List<Mail> mails = new ArrayList<>();
        OutboxDrain.drain(appDataSource, json, new NotificationDeliveryWorker(appDataSource,
                new NotificationTemplates(), new LoggingPushSender(), new LoggingWebPushSender(),
                (to, subject, body) -> {
                    mails.add(new Mail(to, subject, body));
                    return new EmailSender.EmailResult.Sent("test");
                }, event -> false, json));

        assertThat(emailDeliveries(author)).containsExactly("REVIEW_HIDDEN SENT", "REVIEW_REMOVED SENT",
                "REVIEW_SUBMITTED_FOR_MODERATION SENT", "REVIEW_APPROVED SENT");
        List<Mail> toAuthor = mails.stream().filter(mail -> mail.to().equals(address)).toList();
        String[] says = {"hidden", "removed", "submitted for moderation", "approved"};
        assertThat(toAuthor).hasSameSizeAs(says);
        for (int i = 0; i < says.length; i++) {
            assertThat(toAuthor.get(i).subject()).contains(says[i]).doesNotContain(reason);
            assertThat(toAuthor.get(i).body()).contains(says[i]).doesNotContain(reason);
        }
    }

    /** The author's EMAIL deliveries in the order they were caused, each "CODE STATUS" and the error if there is one. */
    private List<String> emailDeliveries(UUID author) {
        return JdbcClient.create(appDataSource).sql("""
                        SELECT concat_ws(' ', n.code, d.status, d.error_code)
                          FROM notification.notification n
                          JOIN notification.notification_delivery d ON d.notification_id = n.id
                         WHERE n.recipient_id = :author AND d.channel = 'EMAIL' ORDER BY n.created_at""")
                .param("author", author).query(String.class).list();
    }

    /**
     * Test setup only: moves the author's cooldown after a removal 31 days into the past, triggers off. In UTC, like the
     * app's own connections: this one takes the JVM's zone, where 30 days across a clock change are not 720 hours, and
     * ck_review_cooldown_window would refuse the row.
     */
    private static void cooldownPassed(UUID author) {
        JdbcClient.create(new SimpleDriverDataSource(new Driver(), PostgresTestContainer.jdbcUrl(DATABASE), MIGRATOR,
                MIGRATOR)).sql("""
                DO $t$
                BEGIN
                 SET LOCAL session_replication_role = replica;
                 SET LOCAL TIME ZONE 'UTC';
                 UPDATE review.review_cooldown
                    SET removed_at = removed_at - interval '31 days', cooldown_until = cooldown_until - interval '31 days'
                  WHERE user_id = '%s';
                END;
                $t$""".formatted(author)).update();
    }
}
