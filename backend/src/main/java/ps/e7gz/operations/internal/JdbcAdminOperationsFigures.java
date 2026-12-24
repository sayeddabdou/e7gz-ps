package ps.e7gz.operations.internal;

import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminOperationsFigures;

/** {@link AdminOperationsFigures} on {@code operations.emergency} and {@code operations.owner_review} (E7-99). */
@Component
class JdbcAdminOperationsFigures implements AdminOperationsFigures {

    private final JdbcClient jdbc;

    JdbcAdminOperationsFigures(DataSource appDataSource) {
        this.jdbc = JdbcClient.create(appDataSource);
    }

    @Override
    public int unresolvedEmergencies() {
        return jdbc.sql("SELECT count(*) FROM operations.emergency WHERE status IN ('ACTIVE','AWAITING_CONFIRMATION')")
                .query(Integer.class).single();
    }

    @Override
    public int openOwnerReviews() {
        return jdbc.sql("SELECT count(*) FROM operations.owner_review WHERE resolved_at IS NULL")
                .query(Integer.class).single();
    }
}
