package com.platform.core.repository;

import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.User;
import com.platform.core.domain.port.UserStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/** Maps table {@code users} (V1__users.sql) with plain JDBC: the table is insert-only. */
@Repository
public class UserStoreAdapter implements UserStore {

    private static final String SELECT =
            "SELECT user_id, phone_number, full_name, password_hash, time_zone, created_at FROM users ";

    private static final RowMapper<User> MAPPER = (rs, row) -> new User(
            rs.getObject("user_id", UUID.class),
            new PhoneNumber(rs.getString("phone_number")),
            rs.getString("full_name"),
            rs.getString("password_hash"),
            ZoneId.of(rs.getString("time_zone")),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    public UserStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(User user) {
        return jdbc.update("INSERT INTO users (user_id, phone_number, full_name, password_hash, time_zone, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (phone_number) DO NOTHING",
                user.userId(), user.phoneNumber().value(), user.fullName(), user.passwordHash(),
                user.timeZone().getId(), Timestamp.from(user.createdAt())) == 1;
    }

    @Override
    public Optional<User> findById(UUID userId) {
        return jdbc.query(SELECT + "WHERE user_id = ?", MAPPER, userId).stream().findFirst();
    }

    @Override
    public Optional<User> findByPhone(PhoneNumber phoneNumber) {
        return jdbc.query(SELECT + "WHERE phone_number = ?", MAPPER, phoneNumber.value()).stream().findFirst();
    }
}
