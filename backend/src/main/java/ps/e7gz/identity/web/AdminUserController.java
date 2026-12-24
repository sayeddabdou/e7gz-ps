package ps.e7gz.identity.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.common.codes.VerifiedPlayerQualification;
import ps.e7gz.common.codes.VerifiedPlayerStatus;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.MoneyView;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.PageView;
import ps.e7gz.common.web.ResponseMetaFactory;
import ps.e7gz.identity.internal.AccountDeletions;
import ps.e7gz.identity.internal.AdminUsers;
import ps.e7gz.trust.api.AccountStandings;

/**
 * Platform Admin user management (arch 09 §5 "Users", FR-ADM-04): find a customer and see their standing before a trust
 * or points action. In the Sprint 4 contract by PO decision D4 (17 Oct 2026); implemented by E7-66 (PO decision 19 Oct
 * 2026, PR 2). The detail reads standing, Verified Player, points and wallet through those modules' api packages.
 * Deletion requests and anonymisation (O19, FR-ACC-10, PCR-002) are E7-103's; neither is in ADR-015's scope (no money
 * or points move, a repeat changes nothing), so the Idempotency-Key is optional.
 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "admin-users")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminUserController {

    private final AdminUsers users;
    private final AccountDeletions deletions;
    private final ResponseMetaFactory meta;

    AdminUserController(AdminUsers users, AccountDeletions deletions, ResponseMetaFactory meta) {
        this.users = users;
        this.deletions = deletions;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "adminListUsers", summary = "Customers, newest first (FR-ADM-04)",
            description = "q matches part of the full name, username or email, or the exact phone, trimmed and "
                    + "case-insensitive. Cursor paging (arch 09 §1.2).")
    public DataResponse<PageView<AdminUserSummary>> list(
            @RequestParam(required = false) @Size(max = 100) String q,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(100) Integer limit) {
        AdminUsers.Page page = users.list(q, cursor, limit);
        return meta.data(new PageView<>(page.items().stream().map(AdminUserSummary::of).toList(), page.nextCursor()));
    }

    @GetMapping("/{userId}")
    @Operation(operationId = "adminGetUser",
            summary = "One customer: profile, standing, active ban, Verified Player, points and wallet (FR-ADM-04)",
            description = "activeBan is the one ACTIVE ban, or null; its banId is what the ban routes take. "
                    + "termsAcceptance is the Terms and Privacy Policy version accepted at registration and when, or "
                    + "null for an account from before that rule (PCR-013, E7-124).")
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    public DataResponse<AdminUserDetail> get(@PathVariable UUID userId) {
        return meta.data(AdminUserDetail.of(users.detail(userId)
                .orElseThrow(() -> new ApiException(ApiErrorCode.NOT_FOUND))));
    }

    @GetMapping("/account-deletion-requests")
    @Operation(operationId = "adminListAccountDeletionRequests",
            summary = "Customers' account deletion requests, newest first (FR-ACC-10, PCR-002)",
            description = "completed=false (the default) is the open queue; true the completed ones, whose name is "
                    + "already blank. Cursor paging (arch 09 §1.2). Complete one with "
                    + "POST /admin/users/{userId}/anonymise.")
    public DataResponse<PageView<AdminAccountDeletionRequest>> deletionRequests(
            @RequestParam(required = false) Boolean completed,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) @Min(1) @Max(100) Integer limit) {
        AccountDeletions.Page page = deletions.list(completed, cursor, limit);
        return meta.data(new PageView<>(page.items().stream().map(AdminAccountDeletionRequest::of).toList(),
                page.nextCursor()));
    }

    @PostMapping("/{userId}/anonymise")
    @Operation(operationId = "adminAnonymiseUser",
            summary = "Delete a customer's account: audited anonymisation, O19 (FR-ACC-10, FR-TRN-26)",
            description = "Blanks name, email and password, tombstones the phone, ends every session and push device, "
                    + "removes the customer's Reviews from public view, cancels every open Online Booking with "
                    + "terminalReason ACCOUNT_DELETED (PCR-016; one already started continues), makes every live "
                    + "Tournament participation INELIGIBLE/ACCOUNT_DELETED and completes the open deletion request, if "
                    + "any (deletionRequestId; null without one). Booking history, ledgers and audit are kept; the "
                    + "Wallet and Points are lost (PCR-015). An account already deleted is ACCOUNT_DELETED: a client "
                    + "retrying after a lost answer reads it as already done (no Idempotency-Key; ADR-015 scope).")
    @ApiError(status = 404, codes = ApiErrorCode.NOT_FOUND)
    @ApiError(status = 403, codes = ApiErrorCode.ACCOUNT_DELETED)
    public DataResponse<AdminUserAnonymisation> anonymise(@PathVariable UUID userId,
                                                          @Valid @RequestBody AdminUserAnonymiseRequest request,
                                                          @AuthenticationPrincipal AuthenticatedSubject admin) {
        return meta.data(AdminUserAnonymisation.of(deletions.anonymise(admin.id(), userId, request.reason())));
    }

    @Schema(name = "AdminUserAnonymiseRequest")
    public record AdminUserAnonymiseRequest(
            @NotBlank @Size(max = 500) @Schema(example = "Customer asked in the app.") String reason) {
    }

    @Schema(name = "AdminUserAnonymisation")
    public record AdminUserAnonymisation(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID userId,
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID anonymisationId,
            @NotNull @Schema(example = "2026-11-29T10:00:00Z") Instant anonymisedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The customer request it completed; null when there was none.")
            UUID deletionRequestId) {

        static AdminUserAnonymisation of(AccountDeletions.Anonymised done) {
            return new AdminUserAnonymisation(done.userId(), done.anonymisationId(), done.anonymisedAt(),
                    done.deletionRequestId());
        }
    }

    @Schema(name = "AdminAccountDeletionRequest")
    public record AdminAccountDeletionRequest(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID deletionRequestId,
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID userId,
            @NotNull @Schema(description = "Empty once completed (anonymised).", example = "Omar Hassan")
            String fullName,
            @NotNull @Schema(example = "omar_h") String username,
            @NotNull @Schema(example = "2026-11-29T10:00:00Z") Instant requestedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, example = "2026-11-30T09:00:00Z")
            Instant completedAt) {

        static AdminAccountDeletionRequest of(AccountDeletions.RequestRow row) {
            return new AdminAccountDeletionRequest(row.deletionRequestId(), row.userId(), row.fullName(),
                    row.username(), row.requestedAt(), row.completedAt());
        }
    }

    /** The FR-ADM-04 columns. Account status is banned and deleted (anonymised), each a flag. */
    @Schema(name = "AdminUserSummary")
    public record AdminUserSummary(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID userId,
            @NotNull @Schema(example = "Omar Hassan") String fullName,
            @NotNull @Schema(example = "omar_h") String username,
            @NotNull @Schema(example = "+201001234567") String phone,
            @NotNull @Schema(example = "omar@example.com") String email,
            @NotNull Boolean phoneVerified,
            @NotNull VerifiedPlayerStatus verifiedPlayerStatus,
            @NotNull @Schema(description = "Completed attended bookings (FR-ACC-11).", example = "6")
            Integer completedBookings,
            @NotNull @Schema(example = "1") Integer consecutiveNoShows,
            @NotNull @Schema(example = "0") Integer penaltyStage,
            @NotNull @Schema(description = "An ACTIVE ban now.") Boolean banned,
            @NotNull @Schema(description = "Anonymised (FR-ACC-10).") Boolean deleted,
            @NotNull @Schema(example = "2026-09-30T12:00:00Z") Instant joinedAt) {

        /** An anonymised account has no phone any more (FR-ACC-10): it is shown empty, like its name and email. */
        static AdminUserSummary of(AdminUsers.User user) {
            AdminUsers.Account account = user.account();
            return new AdminUserSummary(account.userId(), account.fullName(), account.username(),
                    account.phone() == null ? "" : account.phone(), account.email(), account.phoneVerified(),
                    user.verifiedPlayer().status(), user.verifiedPlayer().completedBookings(),
                    user.standing().consecutiveNoShows(), user.standing().penaltyStage(), user.standing().banned(),
                    account.deleted(), account.joinedAt());
        }
    }

    @Schema(name = "AdminUserDetail")
    public record AdminUserDetail(
            @NotNull AdminUserSummary user,
            @NotNull Boolean emailVerified,
            @NotNull @Schema(example = "3") Integer currentThreshold,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) AdminUserActiveBan activeBan,
            @NotNull VerifiedPlayerQualification verifiedPlayerQualification,
            @NotNull @Schema(example = "1200") Integer pointsBalance,
            @NotNull MoneyView walletBalance,
            @NotNull @Schema(example = "K7M3QX9P") String referralCode,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "Recorded at registration (PCR-013); null for an account from before that rule.")
            AdminUserTermsAcceptance termsAcceptance) {

        static AdminUserDetail of(AdminUsers.Detail detail) {
            AdminUsers.User user = detail.user();
            return new AdminUserDetail(AdminUserSummary.of(user), user.account().emailVerified(),
                    user.standing().currentThreshold(), AdminUserActiveBan.of(user.standing().activeBan()),
                    user.verifiedPlayer().qualification(), detail.balances().points(),
                    MoneyView.of(detail.balances().wallet()), user.account().referralCode(),
                    AdminUserTermsAcceptance.of(detail.termsAcceptance()));
        }
    }

    /** The Terms of Use and Privacy Policy version a customer accepted at registration, and when (PCR-013 item 4). */
    @Schema(name = "AdminUserTermsAcceptance")
    public record AdminUserTermsAcceptance(
            @NotNull @Schema(example = "2026-11-15") String version,
            @NotNull @Schema(description = "The registration's server instant.", example = "2026-11-17T10:00:00Z")
            Instant acceptedAt) {

        /** {@code null} when nothing was recorded. */
        static AdminUserTermsAcceptance of(AdminUsers.TermsAcceptance acceptance) {
            return acceptance == null ? null : new AdminUserTermsAcceptance(acceptance.version(), acceptance.acceptedAt());
        }
    }

    @Schema(name = "AdminUserActiveBan")
    public record AdminUserActiveBan(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID banId,
            @NotNull @Schema(example = "0") Integer penaltyStage,
            @NotNull @Schema(example = "2026-11-02T18:00:00Z") Instant activatedAt,
            @NotNull @Schema(example = "2026-11-09T18:00:00Z") Instant endsAt) {

        /** {@code null} when no ban is in force. */
        static AdminUserActiveBan of(AccountStandings.Ban ban) {
            return ban == null ? null
                    : new AdminUserActiveBan(ban.banId(), ban.penaltyStage(), ban.activatedAt(), ban.endsAt());
        }
    }
}
