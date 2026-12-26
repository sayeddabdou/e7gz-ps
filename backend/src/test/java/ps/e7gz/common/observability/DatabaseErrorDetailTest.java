package ps.e7gz.common.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import ps.e7gz.common.persistence.DataSourceConfig;
import ps.e7gz.support.IntegrationTest;

/**
 * NFR-21, E7-100: a refused write makes PostgreSQL quote the whole row ("Failing row contains (...)": names, hashes) in
 * the error's detail. No pattern can recognise a name, so the driver must keep the detail out of the message that is
 * logged, kept as a job's last error and copied into an admin alert.
 */
class DatabaseErrorDetailTest extends IntegrationTest {

    @Autowired ApplicationContext context;

    @ParameterizedTest
    @ValueSource(strings = {"appDataSource", DataSourceConfig.ADMIN_DATA_SOURCE})
    void theRowADatabaseErrorQuotesIsNotInItsMessage(String dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(dataSource, DataSource.class));

        // Built from two parts, because Spring's own message repeats the statement
        Throwable refused = catchThrowable(() -> jdbc.execute("""
                DO $$ BEGIN
                    RAISE check_violation USING MESSAGE = 'row refused by ck_example',
                                                DETAIL = 'Failing row contains (Mona' || ' Adel).';
                END $$"""));

        assertThat(refused).hasStackTraceContaining("row refused by ck_example");
        assertThat(refused.getMessage() + refused.getCause().getMessage()).doesNotContain("Mona Adel");
    }
}
