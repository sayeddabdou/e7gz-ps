package ps.e7gz.common.observability;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * What may leave the process in a log line (NFR-21, arch 10 section 6; Sprint 0 review S-10, E7-100). Structured fields
 * are an allowlist: a field whose name is not in {@link #FIELDS} is dropped, whatever it holds, so a new one is a
 * decision made here and never an accident. Free text (messages, exception text) cannot be allowlisted, so what looks
 * like a phone number, a token or a {@code credential=value} pair in it is masked.
 */
public final class LogRedaction {

    static final String MASK = "[REDACTED]";

    /** Every structured field a log line may carry (arch 11 section 5.1), besides the time, level, logger and thread. */
    static final Set<String> FIELDS = Set.of("correlationId", "clientCorrelationId", "principalType", "method",
            "endpoint", "status", "outcome", "durationMs", "jobType", "jobId", "attempt", "eventType", "eventId");

    private static final String CREDENTIAL =
            "password|passwd|passcode|secret|token|otp|authorization|cookie|credential|api[-_]?key"
                    + "|private[-_]?key|access[-_]?key|signature|jwt";

    /** A name that must never be a log field, however it is spelled ({@code ownerPassword}, {@code refresh_token}). */
    static final Pattern CREDENTIAL_NAME = Pattern.compile(
            "(?i).*(password|passwd|passcode|secret|token|otp|authorization|cookie|credential|api[-_]?key"
                    + "|private[-_]?key|access[-_]?key|signature|jwt).*|(?i)(.*[-_])?(pin|pwd)|.*(Pin|Pwd)");

    /** {@code Bearer x}, and a JWT anywhere. */
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]*)?");

    /** {@code password=x}, {@code "refreshToken": "x"}, {@code otp: 123456}. A SQL parameter {@code =?} is kept. */
    private static final Pattern PAIR = Pattern.compile(
            "(?i)(\"?[a-z0-9_.-]*(?:(?:" + CREDENTIAL + ")[a-z0-9_-]*|pin|pwd)\"?\\s*[=:]\\s*)(\"[^\"]*\"|(?!\\?)[^\\s,;&)}\\]]+)");

    /** An international number, or an Egyptian mobile number in its local forms; not part of a UUID or a longer number. */
    private static final Pattern PHONE = Pattern.compile(
            "(?<![\\w-])(?:\\+\\d{8,15}|(?:0020|20|0)1[0125]\\d{8})(?![\\w-])");
    private static final int PHONE_KEEP_LAST = 3;

    /** The name in an email address (a database error quotes the value it refused); its domain stays. */
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+)");

    private LogRedaction() {
    }

    /** Whether a structured field of this name may be written. */
    static boolean allowed(String field) {
        return FIELDS.contains(field);
    }

    /** The text with credentials masked and phone numbers cut to their last 3 digits; null stays null. */
    static String text(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String safe = BEARER.matcher(text).replaceAll("$1 " + MASK);
        safe = JWT.matcher(safe).replaceAll(MASK);
        safe = PAIR.matcher(safe).replaceAll("$1" + MASK);
        safe = EMAIL.matcher(safe).replaceAll("***@$1");
        return PHONE.matcher(safe).replaceAll(m -> {
            String phone = m.group();
            return "*".repeat(phone.length() - PHONE_KEEP_LAST) + phone.substring(phone.length() - PHONE_KEEP_LAST);
        });
    }
}
