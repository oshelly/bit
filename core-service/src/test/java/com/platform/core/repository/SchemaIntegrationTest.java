package com.platform.core.repository;

import com.platform.core.AbstractIntegrationTest;
import com.platform.core.UserFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate tx;

    private UUID insertWallet(String balance) {
        return UserFixture.insertCustomerWallet(jdbc, balance, "Asia/Jerusalem");
    }

    private UUID insertTransaction(UUID wallet, UUID funding, String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, initiator_wallet_id, source_wallet_id, "
                        + "target_wallet_id, amount, currency, idempotency_key, request_hash) "
                        + "VALUES (?, 'DEPOSIT', ?, ?, ?, ?, 'ILS', ?, ?)",
                id, wallet, funding, wallet, new BigDecimal(amount), "key-" + id, "h".repeat(64));
        return id;
    }

    private void insertEntry(UUID txId, UUID wallet, String type, String amount) {
        jdbc.update("INSERT INTO wallet.ledger_entries (transaction_id, wallet_id, entry_type, amount, balance_after) "
                + "VALUES (?, ?, ?, ?, 0)", txId, wallet, type, new BigDecimal(amount));
    }

    private static final UUID FUNDING_0 = UUID.fromString("00000000-0000-0000-0000-000000000000");

    @Test
    void sixteenDeterministicFundingWalletsAreSeeded() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wallet.wallets WHERE wallet_type = 'SYSTEM_FUNDING'", Integer.class);
        Integer deterministic = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wallet.wallets WHERE wallet_type = 'SYSTEM_FUNDING' AND user_id IS NULL "
                        + "AND wallet_id IN (SELECT ('00000000-0000-0000-0000-' || lpad(to_hex(s), 12, '0'))::uuid "
                        + "FROM generate_series(0, 15) AS s)",
                Integer.class);
        assertThat(count).isEqualTo(16);
        assertThat(deterministic).isEqualTo(16);
    }

    @Test
    void timeZoneColumnIsNotNullAndDefaultsToJerusalemIncludingFundingWallets() {
        UUID id = insertWallet("0");

        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallet.wallets WHERE wallet_id = ?", String.class, id))
                .isEqualTo("Asia/Jerusalem");
        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallet.wallets WHERE wallet_id = ?", String.class, FUNDING_0))
                .isEqualTo("Asia/Jerusalem");
        assertThat(jdbc.queryForObject(
                "SELECT is_nullable FROM information_schema.columns WHERE table_name = 'wallets' AND column_name = 'time_zone'",
                String.class)).isEqualTo("NO");
        assertThat(jdbc.queryForObject(
                "SELECT character_maximum_length FROM information_schema.columns "
                        + "WHERE table_name = 'wallets' AND column_name = 'time_zone'", Integer.class)).isEqualTo(64);
    }

    @Test
    void customerWalletBalanceCannotBeNegative() {
        assertThatThrownBy(() -> insertWallet("-0.0001")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void fundingWalletBalanceMayBeNegative() {
        // Rolled back so the seeded set of funding wallets stays exactly 16.
        BigDecimal balance = tx.execute(status -> {
            status.setRollbackOnly();
            UUID id = UUID.randomUUID();
            jdbc.update("INSERT INTO wallet.wallets (wallet_id, currency, wallet_type, balance) "
                    + "VALUES (?, 'ILS', 'SYSTEM_FUNDING', -10)", id);
            return jdbc.queryForObject("SELECT balance FROM wallet.wallets WHERE wallet_id = ?", BigDecimal.class, id);
        });
        assertThat(balance).isEqualByComparingTo("-10");
    }

    @Test
    void walletIsUniquePerUser() {
        UUID user = UserFixture.insertUser(jdbc);
        UserFixture.insertWalletFor(jdbc, user, "0", "Asia/Jerusalem");
        assertThatThrownBy(() -> UserFixture.insertWalletFor(jdbc, user, "0", "Asia/Jerusalem"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void onlyIlsCurrencyIsAllowed() {
        UUID user = UserFixture.insertUser(jdbc);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO wallet.wallets (wallet_id, user_id, currency) VALUES (?, ?, 'USD')",
                UUID.randomUUID(), user)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void customerWalletRequiresAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO wallet.wallets (wallet_id, user_id, currency) VALUES (?, NULL, 'ILS')", UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO wallet.wallets (wallet_id, user_id, currency) VALUES (?, ?, 'ILS')",
                UUID.randomUUID(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void fundingWalletCannotBelongToAUser() {
        UUID user = UserFixture.insertUser(jdbc);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO wallet.wallets (wallet_id, user_id, currency, wallet_type) VALUES (?, ?, 'ILS', 'SYSTEM_FUNDING')",
                UUID.randomUUID(), user)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void userDirectoryPhoneIsUniqueAndMustBeStrictE164() {
        String phone = UserFixture.randomPhone();
        UserFixture.insertUser(jdbc, phone, "A", "Asia/Jerusalem");
        assertThatThrownBy(() -> UserFixture.insertUser(jdbc, phone, "B", "Asia/Jerusalem"))
                .isInstanceOf(DataAccessException.class);
        for (String bad : new String[] {"0501234567", "+0501234567", "+97250", "972501234567", "+97250123456789012"}) {
            assertThatThrownBy(() -> UserFixture.insertUser(jdbc, bad, "C", "Asia/Jerusalem"))
                    .as(bad).isInstanceOf(DataAccessException.class);
        }
    }

    @Test
    void userDirectoryRejectsBlankNameAndRequiresATimeZoneAndSyncTime() {
        assertThatThrownBy(() -> UserFixture.insertUser(jdbc, UserFixture.randomPhone(), "   ", "Asia/Jerusalem"))
                .isInstanceOf(DataAccessException.class);
        for (String column : new String[] {"time_zone", "synced_at", "full_name", "phone_number"}) {
            assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns "
                    + "WHERE table_schema = 'wallet' AND table_name = 'user_directory' AND column_name = ?",
                    String.class, column)).as(column).isEqualTo("NO");
        }
    }

    @Test
    void walletSchemaOwnsEveryTableAndItsOwnFlywayHistoryAndHasNoUsersTable() {
        List<String> tables = jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = 'wallet' AND table_type = 'BASE TABLE'", String.class);
        assertThat(tables).contains("user_directory", "wallets", "transactions", "ledger_entries", "outbox_events",
                "payment_requests", "flyway_schema_history").doesNotContain("users");
    }

    @Test
    void noForeignKeyLeavesTheWalletSchema() {
        Integer crossSchemaForeignKeys = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.referential_constraints rc
                JOIN information_schema.table_constraints fk ON fk.constraint_name = rc.constraint_name
                     AND fk.constraint_schema = rc.constraint_schema
                JOIN information_schema.table_constraints pk ON pk.constraint_name = rc.unique_constraint_name
                     AND pk.constraint_schema = rc.unique_constraint_schema
                WHERE fk.constraint_schema = 'wallet' AND pk.constraint_schema <> 'wallet'
                """, Integer.class);
        assertThat(crossSchemaForeignKeys).isZero();
    }

    @Test
    void outboxEventsMayBeAppendedWithoutALedgerTransaction() {
        jdbc.update("INSERT INTO wallet.outbox_events (event_id, aggregate_id, transaction_id, event_type, payload) "
                + "VALUES (?, ?, NULL, 'WALLET_PROVISIONED', '{}'::jsonb)", UUID.randomUUID(), UUID.randomUUID());
    }

    @Test
    void transactionIdempotencyKeyIsUniquePerInitiator() {
        UUID wallet = insertWallet("0");
        jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, initiator_wallet_id, source_wallet_id, "
                        + "target_wallet_id, amount, currency, idempotency_key, request_hash) "
                        + "VALUES (?, 'DEPOSIT', ?, ?, ?, 1, 'ILS', 'same-key', ?)",
                UUID.randomUUID(), wallet, FUNDING_0, wallet, "h".repeat(64));
        assertThatThrownBy(() -> jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, "
                        + "initiator_wallet_id, source_wallet_id, target_wallet_id, amount, currency, idempotency_key, "
                        + "request_hash) VALUES (?, 'DEPOSIT', ?, ?, ?, 1, 'ILS', 'same-key', ?)",
                UUID.randomUUID(), wallet, FUNDING_0, wallet, "h".repeat(64))).isInstanceOf(DataAccessException.class);
    }

    @Test
    void transactionRejectsNonPositiveAmountSelfTransferAndInvalidStatus() {
        UUID wallet = insertWallet("0");
        assertThatThrownBy(() -> insertTransaction(wallet, FUNDING_0, "0")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, "
                        + "initiator_wallet_id, source_wallet_id, target_wallet_id, amount, currency, idempotency_key, "
                        + "request_hash) VALUES (?, 'TRANSFER', ?, ?, ?, 1, 'ILS', 'self', ?)",
                UUID.randomUUID(), wallet, wallet, wallet, "h".repeat(64))).isInstanceOf(DataAccessException.class);
        UUID ok = insertTransaction(wallet, FUNDING_0, "1");
        assertThatThrownBy(() -> jdbc.update("UPDATE wallet.transactions SET status = 'BOGUS' WHERE transaction_id = ?", ok))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void transactionDefaultsToPending() {
        UUID wallet = insertWallet("0");
        UUID id = insertTransaction(wallet, FUNDING_0, "1");
        assertThat(jdbc.queryForObject("SELECT status FROM wallet.transactions WHERE transaction_id = ?", String.class, id))
                .isEqualTo("PENDING");
    }

    @Test
    void balancedLedgerEntriesCommit() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        tx.executeWithoutResult(s -> {
            insertEntry(txId, FUNDING_0, "DEBIT", "-10");
            insertEntry(txId, wallet, "CREDIT", "10");
        });
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM wallet.ledger_entries WHERE transaction_id = ?",
                BigDecimal.class, txId)).isEqualByComparingTo("0");
    }

    @Test
    void unbalancedLedgerEntriesAreRejectedAtCommit() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            insertEntry(txId, FUNDING_0, "DEBIT", "-10");
            insertEntry(txId, wallet, "CREDIT", "9.9999");
        })).isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE transaction_id = ?",
                Integer.class, txId)).isZero();
    }

    @Test
    void singleSidedLedgerEntryIsRejectedAtCommit() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> insertEntry(txId, wallet, "CREDIT", "10")))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void ledgerEntrySignMustMatchEntryType() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        assertThatThrownBy(() -> insertEntry(txId, wallet, "CREDIT", "-10")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertEntry(txId, wallet, "DEBIT", "10")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void ledgerAllowsExactlyOneEntryPerTypePerTransaction() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            insertEntry(txId, FUNDING_0, "DEBIT", "-15");
            insertEntry(txId, wallet, "CREDIT", "10");
            insertEntry(txId, wallet, "CREDIT", "5");
        })).isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE transaction_id = ?",
                Integer.class, txId)).isZero();
    }

    @Test
    void ledgerEntriesAreImmutable() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "10");
        tx.executeWithoutResult(s -> {
            insertEntry(txId, FUNDING_0, "DEBIT", "-10");
            insertEntry(txId, wallet, "CREDIT", "10");
        });
        assertThatThrownBy(() -> jdbc.update("UPDATE wallet.ledger_entries SET amount = 11 WHERE transaction_id = ?", txId))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM wallet.ledger_entries WHERE transaction_id = ?", txId))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("immutable");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE transaction_id = ?",
                Integer.class, txId)).isEqualTo(2);
    }

    @Test
    void outboxDefaultsAndConstraints() {
        UUID wallet = insertWallet("0");
        UUID txId = insertTransaction(wallet, FUNDING_0, "1");
        UUID eventId = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.outbox_events (event_id, aggregate_id, transaction_id, event_type, payload) "
                + "VALUES (?, ?, ?, 'DEPOSIT_CREATED', '{}'::jsonb)", eventId, wallet, txId);

        assertThat(jdbc.queryForObject("SELECT status FROM wallet.outbox_events WHERE event_id = ?", String.class, eventId))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT retry_count FROM wallet.outbox_events WHERE event_id = ?", Integer.class, eventId))
                .isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE wallet.outbox_events SET retry_count = -1 WHERE event_id = ?", eventId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE wallet.outbox_events SET status = 'PUBLISHED' WHERE event_id = ?", eventId))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void aTransactionCanBeReversedAtMostOnce() {
        UUID sender = insertWallet("0");
        UUID recipient = insertWallet("0");
        UUID original = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, initiator_wallet_id, source_wallet_id, "
                + "target_wallet_id, amount, currency, idempotency_key, request_hash) "
                + "VALUES (?, 'TRANSFER', ?, ?, ?, 5, 'ILS', ?, ?)",
                original, sender, sender, recipient, "k-" + original, "h".repeat(64));
        String insertReversal = "INSERT INTO wallet.transactions (transaction_id, transaction_type, status, initiator_wallet_id, "
                + "source_wallet_id, target_wallet_id, amount, currency, idempotency_key, request_hash, "
                + "reverses_transaction_id) VALUES (?, 'REVERSAL', 'COMPLETED', ?, ?, ?, 5, 'ILS', ?, ?, ?)";
        jdbc.update(insertReversal, UUID.randomUUID(), recipient, recipient, sender, "first", "h".repeat(64), original);

        assertThatThrownBy(() -> jdbc.update(insertReversal, UUID.randomUUID(), sender, recipient, sender, "second",
                "h".repeat(64), original)).isInstanceOf(DataAccessException.class);
    }
}
