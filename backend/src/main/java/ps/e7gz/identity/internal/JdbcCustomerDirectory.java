package ps.e7gz.identity.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ps.e7gz.common.persistence.DataSourceConfig;
import ps.e7gz.identity.api.CustomerDirectory;

/** {@link CustomerDirectory} on the admin connection, like the Platform Admin's own user list ({@link AdminUsers}). */
@Component
class JdbcCustomerDirectory implements CustomerDirectory {

    /** {@code strpos}, not {@code LIKE}: {@code %} and {@code _} are plain characters ({@link CustomerSearch}). */
    static final String SEARCH = """
            SELECT u.id, u.username, u.full_name, CASE WHEN u.anonymised_at IS NULL THEN u.phone_e164 END AS phone
              FROM iam.user_account u
             WHERE strpos(lower(u.username), :q) > 0
                OR strpos(lower(u.full_name), :q) > 0
                OR u.phone_e164 = CAST(:phone AS text)
             ORDER BY CASE WHEN lower(u.username) = :q OR u.phone_e164 = CAST(:phone AS text) THEN 0
                           WHEN strpos(lower(u.username), :q) = 1 OR strpos(lower(u.full_name), :q) = 1 THEN 1
                           ELSE 2 END, lower(u.username), u.id
             LIMIT :limit
            """;

    private final JdbcClient jdbc;

    JdbcCustomerDirectory(@Qualifier(DataSourceConfig.ADMIN_DATA_SOURCE) DataSource adminDataSource) {
        this.jdbc = JdbcClient.create(adminDataSource);
    }

    @Override
    public int registeredBetween(Instant from, Instant to) {
        return jdbc.sql("SELECT count(*) FROM iam.user_account WHERE joined_at >= :from AND joined_at < :to")
                .param("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC))
                .query(Integer.class).single();
    }

    @Override
    public int openDeletionRequests() {
        return jdbc.sql("SELECT count(*) FROM iam.account_deletion_request WHERE completed_at IS NULL")
                .query(Integer.class).single();
    }

    @Override
    public List<Found> search(String text, int limit) {
        return jdbc.sql(SEARCH)
                .param("q", text.strip().toLowerCase(Locale.ROOT)).param("phone", phone(text).orElse(null))
                .param("limit", limit)
                .query((rs, n) -> new Found(rs.getObject("id", UUID.class), rs.getString("username"),
                        rs.getString("full_name"), rs.getString("phone")))
                .list();
    }

    @Override
    public Optional<String> phone(String text) {
        return PhoneNumbers.toE164(text);
    }
}
