package ps.e7gz.identity.internal;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.command.Command;
import ps.e7gz.common.command.CommandContext;
import ps.e7gz.common.command.CommandRunner;
import ps.e7gz.common.command.CommandScope;
import ps.e7gz.common.command.EligibilityCategory;
import ps.e7gz.common.command.LockSet;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.persistence.DataSourceConfig;
import ps.e7gz.identity.api.AccountDeletionBookings;
import ps.e7gz.identity.api.AccountDeletionTournaments;
import ps.e7gz.loyalty.api.LoyaltyBalances;
import ps.e7gz.notification.api.CustomerPushDevices;

/**
 * Account deletion, O19 (E7-103, S7-E2; E7-127; PCR-002, PCR-015, PCR-016, ADR-024, arch 10 section 5.4, FR-ACC-10,
 * FR-TRN-26).
 * <ul>
 *   <li>The Customer asks: {@code iam.request_account_deletion} creates or reuses the one open request and audits it.
 *       It blanks nothing and ends no session. The answer carries the Wallet and Points balances that deletion loses
 *       (PCR-015 items 1-2).</li>
 *   <li>The Platform Admin completes it: one Admin command that names the User in its lock set
 *       ({@code admin.begin_command} then also locks the User's Bookings and live Tournaments) and runs, in this order,
 *       {@code iam.anonymise_user} - PII blanked, phone {@code anonymised:<id>}, refresh tokens revoked, Reviews
 *       REMOVED with the rating refreshed, the open request completed and linked, all audited -, the Booking side
 *       ({@link AccountDeletionBookings}, PCR-016: every open Online Booking becomes CANCELLED/ACCOUNT_DELETED, a
 *       started one continues), the Tournament side ({@link AccountDeletionTournaments}: JOINED and BAN-only rows
 *       become INELIGIBLE/ACCOUNT_DELETED) and the push devices ({@link CustomerPushDevices#revokeAll}, PO decision
 *       24 Oct 2026). The deferred database checks refuse the commit if a part of the anonymisation or of the
 *       Tournament side is missing. Java never calls {@code iam.complete_account_deletion_request}: the anonymisation
 *       does it.</li>
 * </ul>
 * Nothing is deleted and no ledger row is written: bookings, ledgers and audit stay with the anonymised account
 * (PCR-015 item 3, PCR-016 item 3). A new registration on the same phone is a new account at zero (PCR-015 item 4); no
 * fingerprint of the old phone is kept (item 5).
 */
@Component
public class AccountDeletions {

    static final int DEFAULT_PAGE_SIZE = 20;

    /** The open request, if any, and what deletion loses. */
    public record Overview(PendingRequest pendingRequest, LoyaltyBalances.Balances balances) {

        public Overview {
            Objects.requireNonNull(balances, "balances");
        }
    }

    public record PendingRequest(UUID deletionRequestId, Instant requestedAt) {
    }

    /** @param deletionRequestId the Customer request it completed; {@code null} when there was none */
    public record Anonymised(UUID userId, UUID anonymisationId, Instant anonymisedAt, UUID deletionRequestId) {
    }

    /**
     * One request as the Admin's queue shows it; the name is empty once the account is anonymised.
     *
     * @param completedAt {@code null} while open
     */
    public record RequestRow(UUID deletionRequestId, UUID userId, String fullName, String username,
                             Instant requestedAt, Instant completedAt) {
    }

    public record Page(List<RequestRow> items, String nextCursor) {
    }

    private final CommandRunner runner;
    private final LoyaltyBalances balances;
    private final AccountDeletionBookings bookings;
    private final AccountDeletionTournaments tournaments;
    private final CustomerPushDevices pushDevices;
    private final JdbcClient app;
    private final JdbcClient admin;

    AccountDeletions(CommandRunner runner, LoyaltyBalances balances, AccountDeletionBookings bookings,
                     AccountDeletionTournaments tournaments, CustomerPushDevices pushDevices, DataSource appDataSource,
                     @Qualifier(DataSourceConfig.ADMIN_DATA_SOURCE) DataSource adminDataSource) {
        this.runner = runner;
        this.balances = balances;
        this.bookings = bookings;
        this.tournaments = tournaments;
        this.pushDevices = pushDevices;
        this.app = JdbcClient.create(appDataSource);
        this.admin = JdbcClient.create(adminDataSource);
    }

    // -------------------------------------------------------------------------------------------- the Customer

    /**
     * The Delete Account screen before confirming (PCR-015 item 2): the open request, if any, and both balances. A
     * read: the token check already refused an anonymised account (arch 10 section 2.3).
     */
    public Overview overview(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        return new Overview(pending(app, userId).orElse(null), balances(userId));
    }

    /** Creates the open request, or returns the one already open (PCR-002). Also for a banned Customer. */
    public Overview request(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        PendingRequest pending = runner.run(new CustomerCommand<>(userId, ctx -> {
            requireActive(ctx, userId);
            ctx.jdbc().sql("SELECT iam.request_account_deletion(:user, :correlation)")
                    .param("user", userId).param("correlation", CorrelationId.require()).query(UUID.class).single();
            return pending(ctx.jdbc(), userId).orElseThrow();
        }));
        return new Overview(pending, balances(userId));
    }

    // ---------------------------------------------------------------------------------------- the Platform Admin

    /**
     * O19 completion (arch 03 section 4.1 {@code anonymiseAccount}). An unknown User is {@code NOT_FOUND}; an account
     * already anonymised is {@code ACCOUNT_DELETED} (arch 09 section 1.5) and nothing changes.
     */
    public Anonymised anonymise(UUID adminId, UUID userId, String reason) {
        Objects.requireNonNull(adminId, "adminId");
        Objects.requireNonNull(userId, "userId");
        String why = Objects.requireNonNull(reason, "reason").strip();
        // The database checks these too (anonymise_user), but with plain RAISEs no guard identifier maps: without
        // the Java checks a blank reason or a deleted account would answer 500 (arch 09 section 1.5).
        if (why.isEmpty()) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "reason");
        }
        // admin.begin_command refuses a User it cannot lock; an unknown one is NOT_FOUND before it (ids never vanish).
        if (!admin.sql("SELECT EXISTS (SELECT 1 FROM iam.user_account WHERE id = :id)").param("id", userId)
                .query(Boolean.class).single()) {
            throw new ApiException(ApiErrorCode.NOT_FOUND);
        }
        CommandScope scope = CommandScope.admin(adminId, CorrelationId.require(),
                LockSet.builder().users(userId).build());
        return runner.run(new AdminCommand<>(scope, ctx -> {
            requireActive(ctx, userId);
            UUID anonymisation = ctx.jdbc().sql("SELECT iam.anonymise_user(:user, :reason)")
                    .param("user", userId).param("reason", why).query(UUID.class).single();
            bookings.accountDeleted(ctx, userId);
            tournaments.accountDeleted(ctx, userId);
            pushDevices.revokeAll(ctx, userId);
            UUID request = ctx.jdbc().sql("""
                            SELECT id FROM iam.account_deletion_request WHERE anonymisation_id = :anonymisation""")
                    .param("anonymisation", anonymisation).query(UUID.class).optional().orElse(null);
            return new Anonymised(userId, anonymisation, ctx.commandNow(), request);
        }));
    }

    /**
     * The Admin's queue (arch 09 section 5 "Users"): open ({@code completed=false}, the default) or completed
     * requests, newest request first, keyset cursor paging (arch 09 section 1.2). A malformed cursor is
     * {@code VALIDATION_FAILED}.
     */
    public Page list(Boolean completed, String cursor, Integer limit) {
        Position after = decode(cursor);
        int size = limit == null ? DEFAULT_PAGE_SIZE : limit;
        List<RequestRow> rows = admin.sql("""
                        SELECT r.id, r.user_id, u.full_name, u.username, r.requested_at, r.completed_at
                          FROM iam.account_deletion_request r
                          JOIN iam.user_account u ON u.id = r.user_id
                         WHERE (r.completed_at IS NOT NULL) = :completed
                           AND (CAST(:afterAt AS timestamptz) IS NULL
                                OR (r.requested_at, r.id) < (CAST(:afterAt AS timestamptz), CAST(:afterId AS uuid)))
                         ORDER BY r.requested_at DESC, r.id DESC
                         LIMIT :limit""")
                .param("completed", Boolean.TRUE.equals(completed))
                .param("afterAt", after == null ? null : OffsetDateTime.ofInstant(after.requestedAt(), ZoneOffset.UTC))
                .param("afterId", after == null ? null : after.id())
                .param("limit", size + 1)
                .query((rs, n) -> new RequestRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("full_name"), rs.getString("username"), instant(rs.getObject("requested_at",
                        OffsetDateTime.class)), instant(rs.getObject("completed_at", OffsetDateTime.class))))
                .list();
        boolean more = rows.size() > size;
        List<RequestRow> page = more ? rows.subList(0, size) : rows;
        return new Page(page, more ? encode(new Position(page.getLast().requestedAt(),
                page.getLast().deletionRequestId())) : null);
    }

    // ------------------------------------------------------------------------------------------------ shared

    /** {@code NOT_FOUND} for no such User, {@code ACCOUNT_DELETED} for an anonymised one (FR-ACC-10). */
    private static void requireActive(CommandContext ctx, UUID userId) {
        boolean anonymised = ctx.jdbc().sql("SELECT anonymised_at IS NOT NULL FROM iam.user_account WHERE id = :id")
                .param("id", userId).query(Boolean.class).optional()
                .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND));
        if (anonymised) {
            throw new ApiException(ApiErrorCode.ACCOUNT_DELETED);
        }
    }

    private static Optional<PendingRequest> pending(JdbcClient jdbc, UUID userId) {
        return jdbc.sql("""
                        SELECT id, requested_at FROM iam.account_deletion_request
                         WHERE user_id = :user AND completed_at IS NULL""")
                .param("user", userId)
                .query((rs, n) -> new PendingRequest(rs.getObject("id", UUID.class),
                        instant(rs.getObject("requested_at", OffsetDateTime.class))))
                .optional();
    }

    private LoyaltyBalances.Balances balances(UUID userId) {
        return balances.of(userId)
                .orElseThrow(() -> new IllegalStateException("Customer without loyalty accounts: " + userId));
    }

    private static Instant instant(OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }

    /** A Customer's own account command, locking that User. */
    private record CustomerCommand<R>(UUID userId, Function<CommandContext, R> body) implements Command<R> {

        /** No Venue is in scope, so the category selects no venue rule (ADR-022 names none for account commands). */
        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.A_NEW_ACTIVITY_MARKETPLACE;
        }

        @Override
        public CommandScope scope() {
            return CommandScope.shared(LockSet.builder().users(userId).build());
        }

        @Override
        public R execute(CommandContext context) {
            return body.apply(context);
        }
    }

    /** The Platform Admin's anonymisation; no Venue is in scope, so the category selects no venue rule. */
    private record AdminCommand<R>(CommandScope scope, Function<CommandContext, R> body) implements Command<R> {

        @Override
        public EligibilityCategory eligibilityCategory() {
            return EligibilityCategory.A_NEW_ACTIVITY_MARKETPLACE;
        }

        @Override
        public R execute(CommandContext context) {
            return body.apply(context);
        }
    }

    // ----------------------------------------------------------------------------------------------- cursor

    record Position(Instant requestedAt, UUID id) {
    }

    static String encode(Position position) {
        String plain = position.requestedAt() + "|" + position.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    static Position decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int bar = plain.indexOf('|');
            if (bar < 0) {
                throw new IllegalArgumentException("no separator");
            }
            return new Position(Instant.parse(plain.substring(0, bar)), UUID.fromString(plain.substring(bar + 1)));
        } catch (IllegalArgumentException | DateTimeParseException malformed) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "cursor");
        }
    }
}
