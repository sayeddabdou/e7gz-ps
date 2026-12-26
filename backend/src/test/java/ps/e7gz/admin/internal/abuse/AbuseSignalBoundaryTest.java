package ps.e7gz.admin.internal.abuse;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import ps.e7gz.booking.api.AttendanceBookings;

/**
 * NFR-31, arch 11 section 5.6: the abuse signals have no write path into Trust, Venue status or Booking. Not a list of
 * what is forbidden but of all that is allowed: an admin alert, the job that runs the detection, and a database read.
 */
class AbuseSignalBoundaryTest {

    private static final String PACKAGE = "ps.e7gz.admin.internal.abuse..";

    static final ArchRule ONLY_AN_ADMIN_ALERT_COMES_OUT = classes().that().resideInAPackage(PACKAGE)
            .should().onlyDependOnClassesThat().resideInAnyPackage(PACKAGE, "ps.e7gz.admin.api..",
                    "ps.e7gz.scheduling.api..", "ps.e7gz.common.correlation..", "java..", "javax.sql..",
                    "jakarta.validation..", "org.springframework..", "org.slf4j..")
            .as("the abuse signals reach nothing but the admin alerts (NFR-31)");

    @Test
    void theSignalsDependOnNoTrustVenueOrBookingCommand() {
        var production = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ps.e7gz.admin.internal.abuse");
        assertThat(production.contain(AbuseSignals.class)).isTrue();

        ONLY_AN_ADMIN_ALERT_COMES_OUT.check(production);
    }

    @Test
    void theRuleFiresWhenASignalReachesABookingCommand() {
        var offender = new ClassFileImporter().importClasses(ActsOnASignal.class);

        assertThatThrownBy(() -> ONLY_AN_ADMIN_ALERT_COMES_OUT.check(offender)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("AttendanceBookings");
    }

    /** SQL is a write path ArchUnit cannot see: the queries only read (and the transaction is READ ONLY). */
    @Test
    void theQueriesOnlyRead() {
        for (AbuseSignal signal : AbuseSignal.values()) {
            assertThat(signal.sql().toUpperCase(Locale.ROOT)).as(signal.name())
                    .doesNotContainPattern("\\b(INSERT|UPDATE|DELETE|MERGE|CALL|TRUNCATE)\\b");
        }
    }

    /** What must never be written: a signal that holds a booking command. */
    static final class ActsOnASignal {
        AttendanceBookings bookings;
    }
}
