package ps.e7gz.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.mock.env.MockEnvironment;

/**
 * E7-100 (Sprint 0 review S-10; NFR-21, arch 10 section 6, arch 11 section 5.1): what a log line of the application can
 * hold, through the formatter that writes every one of them.
 */
class LogRedactionTest {

    private static final String VALUE = "s3cr3t-value-9731";
    private final RedactedLogFormatter formatter = new RedactedLogFormatter(new MockEnvironment());

    @ParameterizedTest
    @ValueSource(strings = {"password", "ownerPassword", "passwordHash", "token", "accessToken", "refresh_token",
            "deviceToken", "otp", "otpCode", "secret", "clientSecret", "authorization", "Authorization", "cookie",
            "Set-Cookie", "apiKey", "api_key", "x-api-key", "privateKey", "pin", "ownerPin", "credential", "jwt",
            "signature"})
    void noCredentialNamedFieldSurvives(String field) throws Exception {
        assertThat(LogRedaction.CREDENTIAL_NAME.matcher(field).matches()).as("the name is known").isTrue();

        LoggingEvent event = event("login");
        event.setMDCPropertyMap(Map.of(field, VALUE));
        event.addKeyValuePair(new KeyValuePair(field, VALUE));
        assertThat(formatter.format(event)).doesNotContain(VALUE).doesNotContain("\"" + field + "\"");

        for (String text : new String[] {field + "=" + VALUE, field + ": " + VALUE,
                "{\"" + field + "\": \"" + VALUE + "\", \"n\": 1}"}) {
            assertThat(formatter.format(event("got " + text))).as(text).doesNotContain(VALUE);
        }
    }

    @Test
    void noAllowedFieldIsNamedLikeACredential() {
        assertThat(LogRedaction.FIELDS).noneMatch(name -> LogRedaction.CREDENTIAL_NAME.matcher(name).matches());
    }

    @Test
    void aFieldNobodyAllowedIsDroppedAndAnAllowedOneIsKept() throws Exception {
        LoggingEvent event = event("done");
        event.setMDCPropertyMap(Map.of("correlationId", "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f"));
        event.addKeyValuePair(new KeyValuePair("customerName", "Mona"));
        event.addKeyValuePair(new KeyValuePair("durationMs", 12L));

        JsonNode line = new ObjectMapper().readTree(formatter.format(event));

        assertThat(line.path("message").asText()).isEqualTo("done");
        assertThat(line.path("correlationId").asText()).isEqualTo("018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f");
        assertThat(line.path("durationMs").asLong()).isEqualTo(12);
        assertThat(line.has("customerName")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"+201012345678, **********678", "201012345678, *********678", "01012345678, ********678",
            "00201012345678, ***********678", "+447911123456, **********456"})
    void aPhoneNumberKeepsItsLastThreeDigits(String phone, String masked) {
        assertThat(LogRedaction.text("SMS to " + phone + ".")).isEqualTo("SMS to " + masked + ".");
        assertThat(LogRedaction.text("Key (phone_e164)=(" + phone + ") exists"))
                .isEqualTo("Key (phone_e164)=(" + masked + ") exists");
    }

    /** What an operator needs is not masked: ids, instants, SQL placeholders, prices. */
    @ParameterizedTest
    @ValueSource(strings = {"job 018f3c2a-7b1e-7c4d-9e0f-010123456789 done", "at 2026-12-26T10:12:13.123456789Z",
            "WHERE token_hash = ? AND id = ?", "took 01012 ms", "price 1500.00"})
    void ordinaryTextIsUntouched(String text) {
        assertThat(LogRedaction.text(text)).isEqualTo(text);
    }

    @Test
    void tokensAndAddressesInTextAreMasked() {
        assertThat(LogRedaction.text("sent Bearer abc.def-123456 now")).isEqualTo("sent Bearer [REDACTED] now");
        assertThat(LogRedaction.text("jwt eyJhbGciOi.eyJzdWIi.c2ln end")).isEqualTo("jwt [REDACTED] end");
        assertThat(LogRedaction.text("Key (email)=(mona@example.com)")).isEqualTo("Key (email)=(***@example.com)");
    }

    /** An exception's message is text like any other, in its causes too. */
    @Test
    void theStackTraceIsRedactedToo() {
        LoggingEvent event = event("failed");
        event.setThrowableProxy(new ch.qos.logback.classic.spi.ThrowableProxy(new IllegalStateException("outer",
                new IllegalArgumentException("password=" + VALUE + " phone +201012345678"))));

        assertThat(formatter.format(event)).contains("IllegalArgumentException").contains("**********678")
                .doesNotContain(VALUE).doesNotContain("+201012345678");
    }

    /** The developer's readable format goes through the same redaction. */
    @Test
    void theTextFormatIsRedactedToo() {
        var text = new RedactedLogFormatter(new MockEnvironment().withProperty("e7gz.logging.format", "text"));

        assertThat(text.format(event("otp=" + VALUE + " to +201012345678"))).doesNotStartWith("{")
                .contains("**********678").doesNotContain(VALUE);
    }

    private static LoggingEvent event(String message) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        return new LoggingEvent("test", context.getLogger("ps.e7gz.Test"), Level.INFO, message, null, null);
    }
}
