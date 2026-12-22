package com.platform.core;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Inserts user_directory rows and their wallets directly (no Kafka, no HTTP), for tests that are not about provisioning. */
public final class UserFixture {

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
        jdbc.update("INSERT INTO wallet.user_directory (user_id, phone_number, full_name, time_zone, synced_at) "
                + "VALUES (?, ?, ?, ?, NOW())",
                userId, phone, fullName, timeZone);
        return userId;
    }

    /** Inserts a user and a CUSTOMER wallet with the given balance; returns the wallet id. */
    public static UUID insertCustomerWallet(JdbcTemplate jdbc, String balance, String timeZone) {
        UUID userId = insertUser(jdbc, randomPhone(), "Fixture User", timeZone);
        return insertWalletFor(jdbc, userId, balance, timeZone);
    }

    public static UUID insertWalletFor(JdbcTemplate jdbc, UUID userId, String balance, String timeZone) {
        UUID walletId = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.wallets (wallet_id, user_id, currency, wallet_type, balance, time_zone) "
                + "VALUES (?, ?, 'ILS', 'CUSTOMER', ?, ?)", walletId, userId, new BigDecimal(balance),
                ZoneId.of(timeZone).getId());
        return walletId;
    }

    public static UUID ownerOf(JdbcTemplate jdbc, UUID walletId) {
        return jdbc.queryForObject("SELECT user_id FROM wallet.wallets WHERE wallet_id = ?", UUID.class, walletId);
    }
}
