package ps.e7gz.booking.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.codes.BookingTerminalReason;
import ps.e7gz.common.validation.ReportPeriod;

/** E7-104 (D9): the FR-AUD-11 gauges carry the last published report; NaN before the first run. */
class TerminalReasonMetricsTest {

    private static final ReportPeriod MARCH = new ReportPeriod(LocalDate.parse("2047-03-01"),
            LocalDate.parse("2047-03-31"));

    @Test
    void theGaugesShowTheLastReport() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TerminalReasonMetrics metrics = new TerminalReasonMetrics(registry, Duration.ofMinutes(15));

        assertThat(registry.get("e7gz.report.terminal.bookings").gauge().value()).as("nothing yet").isNaN();

        metrics.publish(new TerminalReasonReports.Report(MARCH, null, 6, 1, 0, Map.of(
                BookingTerminalReason.CUSTOMER_CANCELLED, 2L,
                BookingTerminalReason.RESOURCE_OWNER_REVIEW_REQUIRED, 1L,
                BookingTerminalReason.USER_BANNED, 1L)));

        assertThat(registry.get("e7gz.report.terminal.bookings").gauge().value()).isEqualTo(11);
        assertThat(registry.get("e7gz.report.terminal.unreasoned").gauge().value()).isZero();
        assertThat(registry.get("e7gz.report.terminal.by_cause").tag("cause", "CUSTOMER").gauge().value())
                .isEqualTo(2);
        assertThat(registry.get("e7gz.report.terminal.by_cause").tag("cause", "PLATFORM").gauge().value())
                .isEqualTo(1);
        assertThat(registry.get("e7gz.report.terminal.by_reason").tag("reason", "VENUE_CLOSURE").gauge().value())
                .isZero();
        assertThat(registry.get("e7gz.report.terminal.by_reason").gauges())
                .hasSize(BookingTerminalReason.values().length);
        assertThat(registry.get("e7gz.report.terminal.operational_rate").gauge().value())
                .as("2 of 11, in percent").isCloseTo(18.18, org.assertj.core.data.Offset.offset(0.01));

        metrics.publish(new TerminalReasonReports.Report(MARCH, null, 0, 0, 0, Map.of()));

        assertThat(registry.get("e7gz.report.terminal.bookings").gauge().value()).isZero();
        assertThat(registry.get("e7gz.report.terminal.operational_rate").gauge().value())
                .as("nothing to divide by").isNaN();
    }
}
