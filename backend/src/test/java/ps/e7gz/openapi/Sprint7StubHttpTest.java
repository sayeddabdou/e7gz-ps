package ps.e7gz.openapi;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.common.web.OpenApiConfig;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.fixtures.Fixtures;

/**
 * E7-98 — the Sprint 7 admin stubs through the real security chain. Sprint 7's reviews, account deletion and reports
 * were built directly by E7-102, E7-103 and E7-104 (their own tests); this contract adds only the admin modules that
 * still had no route (packages/api-client/SPRINT-7-CONTRACT.md). Each stub answers 501 until E7-99 fills it; the
 * wrong audience, a missing Idempotency-Key and a bad parameter or body are refused before the stub. E7-99 replaces
 * each 501 line with its own tests.
 */
@AutoConfigureMockMvc
class Sprint7StubHttpTest extends IntegrationTest {

    private static final String BOOKINGS = "/api/v1/admin/bookings";
    private static final String REASON = "{\"reason\":\"Venue confirmed a double sale\"}";

    @Autowired
    MockMvc mvc;

    @Autowired
    AccessTokens accessTokens;

    private String customer;
    private String venue;
    private String admin;

    @BeforeEach
    void signIn() {
        customer = bearer(AuthSubjectType.CUSTOMER, Fixtures.aUser().create().id());
        venue = bearer(AuthSubjectType.VENUE, Fixtures.aVenueAccount().create().id());
        admin = bearer(AuthSubjectType.ADMIN, Fixtures.anAdmin().create().id());
    }

    @Test
    void theAdminReadsAreStubs() throws Exception {
        for (String path : new String[] {"/api/v1/admin/dashboard", "/api/v1/admin/search?q=omar",
                "/api/v1/admin/notifications", "/api/v1/admin/no-shows?from=2026-12-01&to=2026-12-02",
                BOOKINGS + "?status=CONFIRMED&source=ONLINE&activity=PLAYSTATION&q=omar",
                BOOKINGS + "/" + UUID.randomUUID()}) {
            mvc.perform(get(path).header("Authorization", admin)).andExpect(status().isNotImplemented());
        }
    }

    @Test
    void theAdminWritesAreStubs() throws Exception {
        String booking = BOOKINGS + "/" + UUID.randomUUID();
        mvc.perform(write(post(booking + "/cancel"), REASON).header("Authorization", admin))
                .andExpect(status().isNotImplemented());
        mvc.perform(write(post(booking + "/terminate-active"), REASON).header("Authorization", admin))
                .andExpect(status().isNotImplemented());
        mvc.perform(write(post(booking + "/correct"), "{\"reason\":\"Room unusable\",\"serviceFailure\":true}")
                        .header("Authorization", admin))
                .andExpect(status().isNotImplemented());
        mvc.perform(post("/api/v1/admin/notifications/" + UUID.randomUUID() + "/read").header("Authorization", admin))
                .andExpect(status().isNotImplemented());
    }

    @Test
    void theAdminRoutesRefuseTheOtherAudiences() throws Exception {
        // arch 09 §1.1: a customer or venue token never reaches an admin route.
        mvc.perform(get("/api/v1/admin/dashboard").header("Authorization", venue))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(get(BOOKINGS).header("Authorization", customer))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(write(post(BOOKINGS + "/" + UUID.randomUUID() + "/cancel"), REASON).header("Authorization", venue))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/admin/no-shows")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    }

    @Test
    void theParametersAreValidatedBeforeTheStub() throws Exception {
        // The contract's limits and code enums are real: the Admin web relies on them (arch 09 §1.2).
        mvc.perform(get("/api/v1/admin/search").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/admin/search?q=a").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(get(BOOKINGS).param("status", "NOT_A_STATUS").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/admin/no-shows").param("limit", "101").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/admin/notifications").param("limit", "0").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    void theRemediationWritesRefuseAMissingIdempotencyKeyOrField() throws Exception {
        // ADR-015: the three remediation writes require the key (E7-98, PO decision 2 Dec 2026).
        String booking = BOOKINGS + "/" + UUID.randomUUID();
        mvc.perform(json(post(booking + "/cancel"), REASON).header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(write(post(booking + "/terminate-active"), "{\"reason\":\" \"}").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.field").value("reason"));
        mvc.perform(write(post(booking + "/correct"), REASON).header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.field").value("serviceFailure"));
    }

    private String bearer(AuthSubjectType type, UUID id) {
        return "Bearer " + accessTokens.issue(type, id);
    }

    private static MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder request, String body) {
        return json(request, body).header(OpenApiConfig.IDEMPOTENCY_KEY, UUID.randomUUID().toString());
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
