package ps.e7gz.common.observability;

import ch.qos.logback.classic.pattern.ThrowableProxyConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLogFormatter;
import org.springframework.core.env.Environment;

/**
 * Every console log line of the application (arch 11 section 5.1, NFR-21; E7-100): one JSON object per line, its fields
 * and text through {@link LogRedaction}. Set by {@code logging.structured.format.console}.
 *
 * <p>{@code E7GZ_LOG_FORMAT=text} prints a readable line instead, for a developer's own console - redacted all the same,
 * so there is no way to run the application with unredacted logs. JSON is the default: a deployment that forgets the
 * setting still writes what the log sink expects.
 */
public final class RedactedLogFormatter implements StructuredLogFormatter<ILoggingEvent> {

    static final String FORMAT_PROPERTY = "e7gz.logging.format";

    private final boolean text;
    private final ThrowableProxyConverter stackTrace = new ThrowableProxyConverter();
    private final JsonWriter<Map<String, Object>> json = JsonWriter.<Map<String, Object>>of(
            members -> members.addMapEntries(line -> line)).withNewLineAtEnd();

    public RedactedLogFormatter(Environment environment) {
        this.text = "text".equalsIgnoreCase(environment.getProperty(FORMAT_PROPERTY, "json"));
        this.stackTrace.start();
    }

    @Override
    public String format(ILoggingEvent event) {
        Map<String, Object> line = line(event);
        return text ? readable(line) : json.writeToString(line);
    }

    private Map<String, Object> line(ILoggingEvent event) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
        line.put("level", event.getLevel().toString());
        line.put("logger", event.getLoggerName());
        line.put("thread", event.getThreadName());
        line.put("message", LogRedaction.text(event.getFormattedMessage()));
        event.getMDCPropertyMap().forEach((name, value) -> field(line, name, value));
        if (event.getKeyValuePairs() != null) {
            for (KeyValuePair pair : event.getKeyValuePairs()) {
                field(line, pair.key, pair.value);
            }
        }
        if (event.getThrowableProxy() != null) {
            line.put("stackTrace", LogRedaction.text(stackTrace.convert(event)));
        }
        return line;
    }

    private static void field(Map<String, Object> line, String name, Object value) {
        if (value != null && LogRedaction.allowed(name)) {
            line.put(name, value instanceof Number ? value : LogRedaction.text(value.toString()));
        }
    }

    private static String readable(Map<String, Object> line) {
        String stack = (String) line.getOrDefault("stackTrace", "");
        return "%s %5s [%s] [%s] %s : %s%n%s".formatted(line.get("timestamp"), line.get("level"),
                line.getOrDefault("correlationId", ""), line.get("thread"), line.get("logger"), line.get("message"),
                stack);
    }
}
