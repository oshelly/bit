package com.platform.core.repository;

import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.port.UserDirectoryStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/** Maps table {@code wallet.user_directory} (V1__user_directory.sql) with plain JDBC. */
@Repository
public class UserDirectoryStoreAdapter implements UserDirectoryStore {

    private static final String SELECT =
            "SELECT user_id, phone_number, full_name, time_zone, synced_at FROM wallet.user_directory ";

    private static final RowMapper<UserDirectoryEntry> MAPPER = (rs, row) -> new UserDirectoryEntry(
            rs.getObject("user_id", UUID.class),
            new PhoneNumber(rs.getString("phone_number")),
            rs.getString("full_name"),
            ZoneId.of(rs.getString("time_zone")),
            rs.getTimestamp("synced_at").toInstant());

    private final JdbcTemplate jdbc;

    public UserDirectoryStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void upsert(UserDirectoryEntry entry) {
        jdbc.update("INSERT INTO wallet.user_directory (user_id, phone_number, full_name, time_zone, synced_at) "
                        + "VALUES (?, ?, ?, ?, ?) "
                        + "ON CONFLICT (user_id) DO UPDATE SET phone_number = EXCLUDED.phone_number, "
                        + "full_name = EXCLUDED.full_name, time_zone = EXCLUDED.time_zone, synced_at = EXCLUDED.synced_at",
                entry.userId(), entry.phoneNumber().value(), entry.fullName(), entry.timeZone().getId(),
                Timestamp.from(entry.syncedAt()));
    }

    @Override
    public Optional<UserDirectoryEntry> findById(UUID userId) {
        return jdbc.query(SELECT + "WHERE user_id = ?", MAPPER, userId).stream().findFirst();
    }

    @Override
    public Optional<UserDirectoryEntry> findByPhone(PhoneNumber phoneNumber) {
        return jdbc.query(SELECT + "WHERE phone_number = ?", MAPPER, phoneNumber.value()).stream().findFirst();
    }
}
