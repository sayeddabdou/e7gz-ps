package ps.e7gz.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static ps.e7gz.support.fixtures.Fixtures.anAdmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ps.e7gz.common.codes.AuthSubjectType;
import ps.e7gz.common.correlation.CorrelationId;
import ps.e7gz.common.security.AccessTokens;
import ps.e7gz.support.IntegrationTest;

/**
 * E7-100 (arch 11 section 5.1): the one line a request leaves on the console - JSON, the route and not the path, the
 * type of the caller and not who they are, the server's correlation ID and the client's as a field of its own (S-13).
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RequestLogHttpTest extends IntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AccessTokens tokens;

    @Test
    void aRequestLeavesOneRedactedLine(CapturedOutput output) throws Exception {
        UUID admin = anAdmin().create().id();
        String token = tokens.issue(AuthSubjectType.ADMIN, admin);
        UUID venue = UUID.randomUUID();
        UUID claimed = UUID.randomUUID();

        JsonNode line = lineOf(output, claimed, get("/api/v1/admin/venues/" + venue + "?phone=01012345678")
                .header("Authorization", "Bearer " + token));

        assertThat(line.path("method").asText()).isEqualTo("GET");
        assertThat(line.path("endpoint").asText()).isEqualTo("/api/v1/admin/venues/{venueId}");
        assertThat(line.path("status").asInt()).isEqualTo(404);
        assertThat(line.path("outcome").asText()).isNotIn("OK", "UNEXPECTED", "");
        assertThat(line.path("principalType").asText()).isEqualTo("ADMIN");
        assertThat(line.path("durationMs").isNumber()).isTrue();
        assertThat(line.path("correlationId").asText()).isNotEmpty().isNotEqualTo(claimed.toString());
        assertThat(line.toString()).doesNotContain(admin.toString()).doesNotContain(venue.toString())
                .doesNotContain("01012345678");
        assertThat(output.getAll()).doesNotContain(token);
    }

    @Test
    void aPathNobodyServesIsNotRepeated(CapturedOutput output) throws Exception {
        JsonNode line = lineOf(output, UUID.randomUUID(), get("/api/v1/customer/no-such-thing/secret-words"));

        assertThat(line.path("endpoint").asText()).isEqualTo("unmatched");
        assertThat(line.toString()).doesNotContain("secret-words");
    }

    /** A refusal the framework answers itself, with no API code, is still an error in the count and in the line. */
    @Test
    void aRefusalWithoutACodeIsNotOk(CapturedOutput output) throws Exception {
        new RequestLogFilter().doFilter(new MockHttpServletRequest("GET", "/uncoded"), new MockHttpServletResponse(),
                (request, response) -> ((HttpServletResponse) response).sendError(431));

        assertThat(output.getAll()).contains("GET unmatched 431 UNEXPECTED").doesNotContain("431 OK");
    }

    private JsonNode lineOf(CapturedOutput output, UUID claimed, MockHttpServletRequestBuilder request)
            throws Exception {
        mvc.perform(request.header(CorrelationId.HEADER, claimed.toString()));
        var lines = output.getAll().lines().filter(l -> l.contains(claimed.toString()) && l.contains("durationMs"))
                .toList();
        assertThat(lines).hasSize(1);
        JsonNode line = new ObjectMapper().readTree(lines.getFirst());
        assertThat(line.path("clientCorrelationId").asText()).isEqualTo(claimed.toString());
        return line;
    }
}
