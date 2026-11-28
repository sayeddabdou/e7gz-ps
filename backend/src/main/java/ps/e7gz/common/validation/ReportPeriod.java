package ps.e7gz.common.validation;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.error.ApiException;

/**
 * The business-date range of a report or revenue read (E7-104, D3): {@code from} and {@code to} both inclusive, on the
 * stored {@code business_date} (FR-AUD-07), never a device date. At most {@link #MAX_DAYS} business dates.
 */
public record ReportPeriod(LocalDate from, LocalDate to) {

    /** A year, a leap day included. */
    public static final int MAX_DAYS = 366;

    public ReportPeriod {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
    }

    /** The last {@code days} business dates, {@code today} included (the metrics window, E7-104 D9). */
    public static ReportPeriod trailing(LocalDate today, int days) {
        if (days < 1 || days > MAX_DAYS) {
            throw new IllegalArgumentException("days must be 1-" + MAX_DAYS + ": " + days);
        }
        return new ReportPeriod(today.minusDays(days - 1L), today);
    }

    /** The range, or {@code VALIDATION_FAILED} on {@code to} when it ends before it starts or spans over a year. */
    public static ReportPeriod of(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "to");
        }
        return new ReportPeriod(from, to);
    }
}
