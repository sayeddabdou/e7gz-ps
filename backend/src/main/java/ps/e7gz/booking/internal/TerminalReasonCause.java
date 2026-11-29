package ps.e7gz.booking.internal;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The four causes of the terminal-reason distribution (FR-AUD-11; PRD §4.2 G3). Derived from the v5.0 §33.2 group of
 * each reason ({@link TerminalReasonGroup#cause()}), never stored. A report value, not a database code.
 */
@Schema(enumAsRef = true, name = "TerminalReasonCause")
public enum TerminalReasonCause {
    CUSTOMER,
    VENUE,
    OPERATIONAL,
    PLATFORM;

    /** PRD §4.2: "the four operational and platform buckets" of the operationally caused cancellation rate. */
    public boolean operationallyCaused() {
        return this == OPERATIONAL || this == PLATFORM;
    }
}
