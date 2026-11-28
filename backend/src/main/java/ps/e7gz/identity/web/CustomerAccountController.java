package ps.e7gz.identity.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.security.AuthenticatedSubject;
import ps.e7gz.common.web.ApiError;
import ps.e7gz.common.web.DataResponse;
import ps.e7gz.common.web.MoneyView;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.common.web.ResponseMetaFactory;
import ps.e7gz.identity.internal.AccountDeletions;

/**
 * The Customer's Delete Account action (arch 09 section 3.1, FR-ACC-10, PCR-002, PCR-015; E7-103). Initiation is a
 * durable request, never a destructive {@code DELETE /customer/account}; a Platform Admin completes it (O19). Not in
 * ADR-015's scope (no booking, commitment, money or points move; a repeat returns the same request), so the
 * Idempotency-Key is optional.
 */
@RestController
@RequestMapping("/api/v1/customer/account/deletion-request")
@Tag(name = "customer-account")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class CustomerAccountController {

    private final AccountDeletions deletions;
    private final ResponseMetaFactory meta;

    CustomerAccountController(AccountDeletions deletions, ResponseMetaFactory meta) {
        this.deletions = deletions;
        this.meta = meta;
    }

    @GetMapping
    @Operation(operationId = "customerGetAccountDeletion",
            summary = "Before deleting: my open deletion request, if any, and the balances deletion loses (PCR-015)",
            description = "pendingRequest is null until the customer asks. The Wallet balance and the Points are lost "
                    + "at deletion: not paid out, not moved, not claimable later (PCR-015 item 1).")
    public DataResponse<CustomerAccountDeletion> get(@AuthenticationPrincipal AuthenticatedSubject customer) {
        return meta.data(CustomerAccountDeletion.of(deletions.overview(customer.id())));
    }

    @PostMapping
    @Operation(operationId = "customerRequestAccountDeletion",
            summary = "Ask for my account to be deleted (FR-ACC-10, PCR-002)",
            description = "Creates the one open request, or returns it when it is already open. Nothing is blanked and "
                    + "no session ends until a Platform Admin completes it; there is no undo route or deadline "
                    + "(PCR-002). Also for a banned customer.")
    @ApiError(status = 403, codes = ApiErrorCode.ACCOUNT_DELETED)
    public DataResponse<CustomerAccountDeletion> request(@AuthenticationPrincipal AuthenticatedSubject customer) {
        return meta.data(CustomerAccountDeletion.of(deletions.request(customer.id())));
    }

    @Schema(name = "CustomerAccountDeletion")
    public record CustomerAccountDeletion(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
                    description = "The open request; null when none.")
            CustomerAccountDeletionRequest pendingRequest,
            @NotNull @Schema(description = "Lost at deletion (PCR-015).", example = "1200") Integer pointsBalance,
            @NotNull @Schema(description = "Lost at deletion (PCR-015).") MoneyView walletBalance) {

        static CustomerAccountDeletion of(AccountDeletions.Overview overview) {
            AccountDeletions.PendingRequest pending = overview.pendingRequest();
            return new CustomerAccountDeletion(pending == null ? null
                    : new CustomerAccountDeletionRequest(pending.deletionRequestId(), pending.requestedAt()),
                    overview.balances().points(), MoneyView.of(overview.balances().wallet()));
        }
    }

    @Schema(name = "CustomerAccountDeletionRequest")
    public record CustomerAccountDeletionRequest(
            @NotNull @Schema(example = "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f") UUID deletionRequestId,
            @NotNull @Schema(example = "2026-11-29T10:00:00Z") Instant requestedAt) {
    }
}
