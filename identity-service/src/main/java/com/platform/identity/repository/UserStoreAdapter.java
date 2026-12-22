package com.platform.identity.repository;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import com.platform.identity.domain.port.UserStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/** Maps table {@code identity.users} (V1__identity_users.sql) with plain JDBC; the schema comes from Flyway's default. */
@Repository
public class UserStoreAdapter implements UserStore {

    private static final String SELECT = "SELECT user_id, phone_number, full_name, password_hash, time_zone, status, "
            + "created_at, activated_at FROM identity.users ";

    private static final RowMapper<User> MAPPER = (rs, row) -> {
        Timestamp activatedAt = rs.getTimestamp("activated_at");
        return new User(
                rs.getObject("user_id", UUID.class),
                new PhoneNumber(rs.getString("phone_number")),
                rs.getString("full_name"),
                rs.getString("password_hash"),
                ZoneId.of(rs.getString("time_zone")),
                UserStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("created_at").toInstant(),
                activatedAt == null ? null : activatedAt.toInstant());
    };

    private final JdbcTemplate jdbc;

    public UserStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(User user) {
        return jdbc.update("INSERT INTO identity.users (user_id, phone_number, full_name, password_hash, time_zone, "
                        + "status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (phone_number) DO NOTHING",
                user.userId(), user.phoneNumber().value(), user.fullName(), user.passwordHash(),
                user.timeZone().getId(), user.status().name(), Timestamp.from(user.createdAt())) == 1;
    }

    @Override
    public Optional<User> findById(UUID userId) {
        return jdbc.query(SELECT + "WHERE user_id = ?", MAPPER, userId).stream().findFirst();
    }

    @Override
    public Optional<User> findByPhone(PhoneNumber phoneNumber) {
        return jdbc.query(SELECT + "WHERE phone_number = ?", MAPPER, phoneNumber.value()).stream().findFirst();
    }

    @Override
    public boolean activateIfProvisioning(UUID userId, Instant activatedAt) {
        return jdbc.update("UPDATE identity.users SET status = 'ACTIVE', activated_at = ? "
                + "WHERE user_id = ? AND status = 'PROVISIONING'", Timestamp.from(activatedAt), userId) == 1;
    }
}
