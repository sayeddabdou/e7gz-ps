package ps.e7gz.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** E7-104 (D6): a rate is two exact counts and a scale-2 HALF_UP percent string, never a float. */
class RateViewTest {

    @Test
    void thePercentIsExactAtScaleTwoRoundedHalfUp() {
        assertThat(RateView.of(1, 3).percent()).isEqualTo("33.33");
        assertThat(RateView.of(2, 3).percent()).isEqualTo("66.67");
        assertThat(RateView.of(1, 8).percent()).as("12.5 exactly").isEqualTo("12.50");
        assertThat(RateView.of(1, 200).percent()).as("0.5 rounds half up").isEqualTo("0.50");
        assertThat(RateView.of(1, 1600).percent()).as("0.0625 -> 0.06").isEqualTo("0.06");
        assertThat(RateView.of(5, 5).percent()).isEqualTo("100.00");
        assertThat(RateView.of(0, 7).percent()).isEqualTo("0.00");
    }

    @Test
    void nothingToDivideByHasNoPercent() {
        RateView none = RateView.of(0, 0);

        assertThat(none.numerator()).isZero();
        assertThat(none.denominator()).isZero();
        assertThat(none.percent()).isNull();
    }

    @Test
    void aNumeratorAboveItsDenominatorIsAProgrammingError() {
        assertThatThrownBy(() -> RateView.of(4, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RateView.of(-1, 3)).isInstanceOf(IllegalArgumentException.class);
    }
}
