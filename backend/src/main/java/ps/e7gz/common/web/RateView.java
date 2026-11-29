package ps.e7gz.common.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A rate on the wire (E7-104, D6): the two exact counts and the percent they give, a decimal string with exactly two
 * places rounded HALF_UP from {@link BigDecimal} - never a float. Null percent when there is nothing to divide by.
 */
@Schema(name = "Rate")
public record RateView(
        @NotNull @Schema(example = "1") Long numerator,
        @NotNull @Schema(example = "3") Long denominator,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, pattern = "^\\d{1,3}\\.\\d{2}$",
                description = "numerator ÷ denominator × 100, two places, HALF_UP; null when the denominator is 0.",
                example = "33.33") String percent) {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** {@code numerator} of {@code denominator}; both counts, {@code 0 <= numerator <= denominator}. */
    public static RateView of(long numerator, long denominator) {
        if (numerator < 0 || numerator > denominator) {
            throw new IllegalArgumentException("Not a rate: " + numerator + " of " + denominator);
        }
        String percent = denominator == 0 ? null
                : BigDecimal.valueOf(numerator).multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP).toPlainString();
        return new RateView(numerator, denominator, percent);
    }
}
