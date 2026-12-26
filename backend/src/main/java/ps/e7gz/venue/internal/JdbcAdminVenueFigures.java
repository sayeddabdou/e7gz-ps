package ps.e7gz.venue.internal;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.admin.api.AdminVenueFigures;
import ps.e7gz.common.codes.MarketplaceStatus;

/** {@link AdminVenueFigures} on {@code venue.venue} (E7-99). */
@Component
class JdbcAdminVenueFigures implements AdminVenueFigures {

    static final String SEARCH = """
            SELECT v.id, v.name, a.name AS area_name, v.marketplace_status
              FROM venue.venue v
              JOIN geo.area a ON a.id = v.area_id
             WHERE strpos(lower(v.name), :q) > 0
             ORDER BY CASE WHEN lower(v.name) = :q THEN 0 WHEN strpos(lower(v.name), :q) = 1 THEN 1 ELSE 2 END,
                      lower(v.name), v.id
             LIMIT :limit
            """;

    private final JdbcClient jdbc;

    JdbcAdminVenueFigures(DataSource appDataSource) {
        this.jdbc = JdbcClient.create(appDataSource);
    }

    @Override
    public int activeVenues() {
        return jdbc.sql("SELECT count(*) FROM venue.venue WHERE marketplace_status = 'ACTIVE'")
                .query(Integer.class).single();
    }

    @Override
    public List<Found> search(String text, int limit) {
        return jdbc.sql(SEARCH).param("q", text.strip().toLowerCase(Locale.ROOT)).param("limit", limit)
                .query((rs, n) -> new Found(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("area_name"), MarketplaceStatus.valueOf(rs.getString("marketplace_status"))))
                .list();
    }
}
