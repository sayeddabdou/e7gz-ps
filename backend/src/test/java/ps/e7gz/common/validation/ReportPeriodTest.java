package ps.e7gz.common.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import ps.e7gz.common.error.ApiException;

/** E7-104 (D3, D9): a report period is inclusive and at most 366 business dates. */
class ReportPeriodTest {

    @Test
    void aYearWithItsLeapDayIsTheLongestPeriod() {
        assertThat(ReportPeriod.of(LocalDate.parse("2048-01-01"), LocalDate.parse("2048-12-31")).to())
                .isEqualTo(LocalDate.parse("2048-12-31"));
        assertThatThrownBy(() -> ReportPeriod.of(LocalDate.parse("2048-01-01"), LocalDate.parse("2049-01-01")))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ReportPeriod.of(LocalDate.parse("2048-01-02"), LocalDate.parse("2048-01-01")))
                .isInstanceOf(ApiException.class);
        assertThat(ReportPeriod.of(LocalDate.parse("2048-01-01"), LocalDate.parse("2048-01-01")).from())
                .isEqualTo(LocalDate.parse("2048-01-01"));
    }

    @Test
    void theTrailingWindowEndsTodayAndHoldsItsDays() {
        ReportPeriod window = ReportPeriod.trailing(LocalDate.parse("2048-03-01"), 30);

        assertThat(window.from()).as("1-29 Feb and 1 Mar: thirty dates").isEqualTo(LocalDate.parse("2048-02-01"));
        assertThat(window.to()).isEqualTo(LocalDate.parse("2048-03-01"));
    }
}
