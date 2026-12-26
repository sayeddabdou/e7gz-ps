package ps.e7gz.review.internal;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminReviewFigures;
import ps.e7gz.common.persistence.DataSourceConfig;

/** {@link AdminReviewFigures} on {@code review.review_report}, on the admin connection as {@link AdminReviews}. */
@Component
class JdbcAdminReviewFigures implements AdminReviewFigures {

    private final JdbcClient jdbc;

    JdbcAdminReviewFigures(@Qualifier(DataSourceConfig.ADMIN_DATA_SOURCE) DataSource adminDataSource) {
        this.jdbc = JdbcClient.create(adminDataSource);
    }

    @Override
    public int openReports() {
        return jdbc.sql("SELECT count(*) FROM review.review_report WHERE resolved_at IS NULL")
                .query(Integer.class).single();
    }
}
