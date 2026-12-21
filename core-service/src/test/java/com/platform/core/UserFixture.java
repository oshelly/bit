package com.platform.core;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Inserts users and their wallets directly (no hashing, no HTTP), for tests that are not about registration. */
public final class UserFixture {

    /** Not a real BCrypt hash: such users can never log in, which is exactly what fixture users should be. */
    public static final String UNUSABLE_HASH = "$2a$04$fixtureFixtureFixtureFixtureFixtureFixtureFixtureFixtu";

    private UserFixture() {
    }

    public static String randomPhone() {
        return "+9725" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }

    public static UUID insertUser(JdbcTemplate jdbc) {
        return insertUser(jdbc, randomPhone(), "Fixture User", "Asia/Jerusalem");
    }

    public static UUID insertUser(JdbcTemplate jdbc, String phone, String fullName, String timeZone) {
        UUID userId = UUID.randomUUID();
        jdbc.update("INSERT INTO users (user_id, phone_number, full_name, password_hash, time_zone) VALUES (?, ?, ?, ?, ?)",
                userId, phone, fullName, UNUSABLE_HASH, timeZone);
        return userId;
    }

    /** Inserts a user and a CUSTOMER wallet with the given balance; returns the wallet id. */
    public static UUID insertCustomerWallet(JdbcTemplate jdbc, String balance, String timeZone) {
        UUID userId = insertUser(jdbc, randomPhone(), "Fixture User", timeZone);
        return insertWalletFor(jdbc, userId, balance, timeZone);
    }

    public static UUID insertWalletFor(JdbcTemplate jdbc, UUID userId, String balance, String timeZone) {
        UUID walletId = UUID.randomUUID();
        jdbc.update("INSERT INTO wallets (wallet_id, user_id, currency, wallet_type, balance, time_zone) "
                + "VALUES (?, ?, 'ILS', 'CUSTOMER', ?, ?)", walletId, userId, new BigDecimal(balance),
                ZoneId.of(timeZone).getId());
        return walletId;
    }

    public static UUID ownerOf(JdbcTemplate jdbc, UUID walletId) {
        return jdbc.queryForObject("SELECT user_id FROM wallets WHERE wallet_id = ?", UUID.class, walletId);
    }
}
