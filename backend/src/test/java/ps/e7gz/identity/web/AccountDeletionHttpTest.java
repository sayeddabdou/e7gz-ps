package ps.e7gz.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ps.e7gz.identity.web.AdminUserHttpTest.OWNER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.identity.internal.TestCustomers;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.fixtures.Fixtures;
import ps.e7gz.support.fixtures.TrustStates;
import ps.e7gz.trust.BanFixtures;

/**
 * E7-103 (S7-E2; PCR-002, PCR-015, ADR-024, arch 10 section 5.4, FR-ACC-10) through the real security chain and
 * database: the Customer asks for deletion ({@code iam.request_account_deletion}), the Platform Admin completes it
 * ({@code iam.anonymise_user}, O19), with the Tournament side and the push devices in the same command.
 */
@AutoConfigureMockMvc
class AccountDeletionHttpTest extends IntegrationTest {

    static final String REQUEST = "/api/v1/customer/account/deletion-request";
    static final String REQUESTS = "/api/v1/admin/users/account-deletion-requests";

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens tokens;

    @Autowired
    ObjectMapper json;

    private UUID admin;

    @BeforeEach
    void signIn() {
        admin = Fixtures.anAdmin().create().id();
    }

    // ------------------------------------------------------------------------------------------- customer request

    /** PCR-015 item 2: before confirming, the screen shows both balances that will be lost; no request yet. */
    @Test
    void beforeAnyRequestTheCustomerSeesTheBalancesAndNoPendingRequest() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        adjustPoints(user, 300);

        mvc.perform(get(REQUEST).header("Authorization", customer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingRequest").value(nullValue()))
                .andExpect(jsonPath("$.data.pointsBalance").value(300))
                .andExpect(jsonPath("$.data.walletBalance.amount").value("0.00"));
    }

    /** One audited request; a repeat returns the same one (PCR-002); balances answered (PCR-015). */
    @Test
    void theRequestIsCreatedOnceAuditedAndAnswersTheBalances() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        adjustPoints(user, 120);

        JsonNode first = data(ask(user).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pointsBalance").value(120))
                .andExpect(jsonPath("$.data.walletBalance.amount").value("0.00")));
        String id = first.path("pendingRequest").path("deletionRequestId").asText();
        assertThat(first.path("pendingRequest").path("requestedAt").asText()).isNotBlank();

        ask(user).andExpect(status().isOk()).andExpect(jsonPath("$.data.pendingRequest.deletionRequestId").value(id));
        mvc.perform(get(REQUEST).header("Authorization", customer(user)))
                .andExpect(jsonPath("$.data.pendingRequest.deletionRequestId").value(id));

        assertThat(OWNER.sql("SELECT count(*) FROM iam.account_deletion_request WHERE user_id = :u")
                .param("u", user).query(Long.class).single()).isEqualTo(1);
        assertThat(audits(user, "ACCOUNT_DELETION_REQUESTED")).isEqualTo(1);
    }

    /** The request alone blanks nothing and ends no session (arch 10 section 5.4). */
    @Test
    void theRequestAloneBlanksNothingAndRevokesNothing() throws Exception {
        Fixtures.User user = Fixtures.aUser().verified().fullName("Still Here").create();
        refreshToken(user.id());
        TestCustomers.insertPushDevice(OWNER, user.id());

        ask(user.id()).andExpect(status().isOk());

        Map<String, Object> row = account(user.id());
        assertThat(row.get("full_name")).isEqualTo("Still Here");
        assertThat(row.get("phone_e164")).isEqualTo(user.phoneE164());
        assertThat(row.get("anonymised_at")).isNull();
        assertThat(liveTokens(user.id())).isEqualTo(1);
        assertThat(TestCustomers.activePushDevices(OWNER, user.id())).isEqualTo(1);
    }

    /** A ban limits new activity, not the right to leave: a banned customer may ask (FR-ACC-17 lets them read too). */
    @Test
    void aBannedCustomerMayAskForDeletion() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        BanFixtures.ban(user, "ACTIVE", TrustStates.dbNow().minus(Duration.ofHours(1)), Duration.ofDays(2));

        ask(user).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingRequest.deletionRequestId").isNotEmpty());
    }

    // ------------------------------------------------------------------------------------------ admin completion

    /**
     * The E7-103 done-when: after completion PII is blank (phone {@code anonymised:<id>}), refresh tokens and push
     * devices are revoked, the review is REMOVED with the rating refreshed, and the request is completed and linked;
     * initiation and completion are both audited, the ledgers and audit history are kept, and no ledger row is
     * written (PCR-015 item 3).
     */
    @Test
    void anonymisingCompletesTheRequestAndEndsEverything() throws Exception {
        Fixtures.User user = Fixtures.aUser().verified().fullName("Leaving Soon").email("leave@example.com").create();
        UUID venue = Fixtures.aVenue().active().create().id();
        String review = data(mvc.perform(post("/api/v1/customer/venues/{v}/review", venue)
                .header("Authorization", customer(user.id())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rating\":5,\"comment\":\"Great rooms\"}")).andExpect(status().isCreated()))
                .path("reviewId").asText();
        adjustPoints(user.id(), 200);
        refreshToken(user.id());
        TestCustomers.insertPushDevice(OWNER, user.id());
        String requestId = data(ask(user.id())).path("pendingRequest").path("deletionRequestId").asText();
        long ledgerRows = ledgerRows(user.id());
        long auditRows = OWNER.sql("SELECT count(*) FROM audit.audit_event WHERE context_user_id = :u")
                .param("u", user.id()).query(Long.class).single();

        JsonNode done = data(anonymise(user.id(), "Customer asked in the app").andExpect(status().isOk()));

        assertThat(done.path("userId").asText()).isEqualTo(user.id().toString());
        assertThat(done.path("deletionRequestId").asText()).isEqualTo(requestId);
        assertThat(done.path("anonymisationId").asText()).isNotBlank();
        Map<String, Object> row = account(user.id());
        assertThat(row.get("full_name")).isEqualTo("");
        assertThat(row.get("email")).isEqualTo("");
        assertThat(row.get("password_hash")).isEqualTo("");
        assertThat(row.get("phone_e164")).isEqualTo("anonymised:" + user.id());
        assertThat(row.get("anonymised_at")).isNotNull();
        assertThat(liveTokens(user.id())).isZero();
        assertThat(TestCustomers.activePushDevices(OWNER, user.id())).isZero();
        assertThat(OWNER.sql("SELECT status FROM review.review WHERE id = CAST(:r AS uuid)").param("r", review)
                .query(String.class).single()).isEqualTo("REMOVED");
        assertThat(OWNER.sql("SELECT coalesce(max(review_count), 0) FROM review.venue_rating_stats WHERE venue_id = :v")
                .param("v", venue).query(Integer.class).single()).isZero();
        assertThat(OWNER.sql("""
                        SELECT completed_at IS NOT NULL AND completed_by_admin_id = :a
                               AND anonymisation_id = CAST(:anon AS uuid)
                          FROM iam.account_deletion_request WHERE id = CAST(:id AS uuid)""")
                .param("a", admin).param("anon", done.path("anonymisationId").asText()).param("id", requestId)
                .query(Boolean.class).single()).isTrue();
        assertThat(audits(user.id(), "ACCOUNT_DELETION_REQUESTED")).isEqualTo(1);
        assertThat(audits(user.id(), "ACCOUNT_DELETION_REQUEST_COMPLETED")).isEqualTo(1);
        assertThat(audits(user.id(), "ACCOUNT_ANONYMISED")).isEqualTo(1);
        assertThat(ledgerRows(user.id())).as("no ledger row at deletion").isEqualTo(ledgerRows);
        assertThat(OWNER.sql("SELECT count(*) FROM audit.audit_event WHERE context_user_id = :u")
                .param("u", user.id()).query(Long.class).single()).isGreaterThan(auditRows);
        assertThat(OWNER.sql("SELECT balance FROM loyalty.points_account WHERE user_id = :u").param("u", user.id())
                .query(Integer.class).single()).as("the ledgers stay with the anonymised account").isEqualTo(200);
    }

    /** The Support path: an Admin may anonymise without a Customer request; nothing is linked. */
    @Test
    void anAccountWithoutARequestCanStillBeAnonymised() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();

        anonymise(user, "Support ticket 1234").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deletionRequestId").value(nullValue()));

        assertThat(audits(user, "ACCOUNT_ANONYMISED")).isEqualTo(1);
    }

    /** FR-ACC-10, arch 09 section 1.5: a command against an anonymised account is ACCOUNT_DELETED. */
    @Test
    void anonymisingTwiceIsAccountDeletedAndChangesNothing() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        anonymise(user, "First").andExpect(status().isOk());

        anonymise(user, "Second").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_DELETED"));

        assertThat(audits(user, "ACCOUNT_ANONYMISED")).isEqualTo(1);
    }

    @Test
    void anUnknownUserIsNotFoundAndABlankReasonIsAValidationFailure() throws Exception {
        anonymise(UUID.randomUUID(), "No one").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        UUID user = Fixtures.aUser().verified().create().id();
        anonymise(user, "   ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(account(user).get("anonymised_at")).isNull();
    }

    /** After deletion the old access token no longer opens the API (arch 10 section 2.3, per-request check). */
    @Test
    void theDeletedCustomersTokenNoLongerWorks() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        String token = customer(user);
        anonymise(user, "Customer asked").andExpect(status().isOk());

        mvc.perform(get(REQUEST).header("Authorization", token)).andExpect(status().isUnauthorized());
    }

    /** The Admin's queue: open requests newest first with keyset pages; a completed one moves to completed=true. */
    @Test
    void theAdminListShowsOpenRequestsThenCompletedOnes() throws Exception {
        String marker = "Del" + UUID.randomUUID().toString().substring(0, 8);
        UUID older = Fixtures.aUser().verified().fullName("Older " + marker).create().id();
        UUID newer = Fixtures.aUser().verified().fullName("Newer " + marker).create().id();
        ask(older).andExpect(status().isOk());
        ask(newer).andExpect(status().isOk());

        JsonNode page = data(list("completed", "false", "limit", "100"));
        assertThat(positionOf(page, newer)).isLessThan(positionOf(page, older));
        JsonNode one = data(list("completed", "false", "limit", "1"));
        assertThat(one.path("items")).hasSize(1);
        assertThat(one.path("nextCursor").asText()).isNotBlank();
        JsonNode second = data(list("completed", "false", "limit", "1", "cursor", one.path("nextCursor").asText()));
        assertThat(second.path("items").get(0).path("deletionRequestId").asText())
                .isNotEqualTo(one.path("items").get(0).path("deletionRequestId").asText());

        anonymise(older, "Customer asked").andExpect(status().isOk());

        assertThat(positionOf(data(list("completed", "false", "limit", "100")), older)).isNegative();
        JsonNode completed = data(list("completed", "true", "limit", "100"));
        JsonNode item = completed.path("items").get(positionOf(completed, older));
        assertThat(item.path("completedAt").asText()).isNotBlank();
        assertThat(item.path("fullName").asText()).as("PII gone").isEmpty();
        mvc.perform(get(REQUESTS).header("Authorization", admin()).param("cursor", "%%%"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(REQUESTS).header("Authorization", admin()).param("limit", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(REQUESTS).header("Authorization", admin()).param("limit", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theRoutesNeedTheRightSubject() throws Exception {
        UUID user = Fixtures.aUser().verified().create().id();
        mvc.perform(get(REQUESTS).header("Authorization", customer(user))).andExpect(status().isForbidden());
        mvc.perform(post(REQUEST).header("Authorization", admin())).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private String customer(UUID user) {
        return "Bearer " + tokens.issue(AuthSubjectType.CUSTOMER, user);
    }

    private String admin() {
        return "Bearer " + tokens.issue(AuthSubjectType.ADMIN, admin);
    }

    private ResultActions ask(UUID user) throws Exception {
        return mvc.perform(post(REQUEST).header("Authorization", customer(user)));
    }

    private ResultActions anonymise(UUID user, String reason) throws Exception {
        return mvc.perform(post("/api/v1/admin/users/{u}/anonymise", user).header("Authorization", admin())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", reason))));
    }

    private ResultActions list(String... params) throws Exception {
        var request = get(REQUESTS).header("Authorization", admin());
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return mvc.perform(request).andExpect(status().isOk());
    }

    private static int positionOf(JsonNode page, UUID user) {
        for (int i = 0; i < page.path("items").size(); i++) {
            if (page.path("items").get(i).path("userId").asText().equals(user.toString())) {
                return i;
            }
        }
        return -1;
    }

    private void adjustPoints(UUID user, int amount) throws Exception {
        mvc.perform(post("/api/v1/admin/points/adjust").header("Authorization", admin())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", user, "amount", amount, "reason", "Test"))))
                .andExpect(status().isOk());
    }

    private JsonNode data(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private static Map<String, Object> account(UUID user) {
        return OWNER.sql("""
                        SELECT full_name, email, password_hash, phone_e164, anonymised_at
                          FROM iam.user_account WHERE id = :u""")
                .param("u", user).query().singleRow();
    }

    private static void refreshToken(UUID user) {
        OWNER.sql("""
                        INSERT INTO iam.auth_refresh_token (id, subject_id, subject_type, token_hash, issued_at, expires_at)
                        VALUES (gen_random_uuid(), :id, 'CUSTOMER', :hash, now(), now() + interval '30 days')""")
                .param("id", user).param("hash", UUID.randomUUID().toString()).update();
    }

    private static long liveTokens(UUID user) {
        return OWNER.sql("""
                        SELECT count(*) FROM iam.auth_refresh_token
                         WHERE subject_type = 'CUSTOMER' AND subject_id = :u AND revoked_at IS NULL""")
                .param("u", user).query(Long.class).single();
    }

    private static long audits(UUID user, String action) {
        return OWNER.sql("SELECT count(*) FROM audit.audit_event WHERE subject_id = :u AND action = :a")
                .param("u", user).param("a", action).query(Long.class).single();
    }

    private static long ledgerRows(UUID user) {
        return OWNER.sql("""
                        SELECT (SELECT count(*) FROM loyalty.points_transaction WHERE points_account_id = :u)
                             + (SELECT count(*) FROM loyalty.wallet_transaction WHERE wallet_account_id = :u)""")
                .param("u", user).query(Long.class).single();
    }
}
