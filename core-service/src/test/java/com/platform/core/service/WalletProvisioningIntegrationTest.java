package com.platform.core.service;

import com.platform.core.AbstractIntegrationTest;
import com.platform.core.UserFixture;
import com.platform.core.domain.UserRegisteredEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Provisioning saga, wallet side, against real PostgreSQL: one ACID transaction, idempotent on redelivery. */
@TestPropertySource(properties = "app.wallet.initial-balance=1000.0000")
class WalletProvisioningIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private WalletProvisioningService provisioning;

    @Autowired
    private JdbcTemplate jdbc;

    private UserRegisteredEvent event() {
        return UserRegisteredEvent.of(UUID.randomUUID(), UserFixture.randomPhone(), "Dana Levi", "Asia/Jerusalem");
    }

    @Test
    void createsDirectoryRowWalletCreditLedgerAndOutboxEventTogether() {
        UserRegisteredEvent event = event();

        assertThat(provisioning.provision(event)).isEqualTo(ProvisioningOutcome.PROVISIONED);

        assertThat(jdbc.queryForObject("SELECT full_name FROM wallet.user_directory WHERE user_id = ?", String.class,
                event.userId())).isEqualTo("Dana Levi");
        UUID walletId = jdbc.queryForObject("SELECT wallet_id FROM wallet.wallets WHERE user_id = ?", UUID.class, event.userId());
        assertThat(jdbc.queryForObject("SELECT balance FROM wallet.wallets WHERE wallet_id = ?", BigDecimal.class, walletId))
                .isEqualByComparingTo("1000.0000");
        List<BigDecimal> entries = jdbc.queryForList(
                "SELECT l.amount FROM wallet.ledger_entries l JOIN wallet.transactions t ON t.transaction_id = l.transaction_id "
                        + "WHERE t.target_wallet_id = ?", BigDecimal.class, walletId);
        assertThat(entries).hasSize(2);
        assertThat(entries.stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT payload::text FROM wallet.outbox_events "
                + "WHERE aggregate_id = ? AND event_type = 'WALLET_PROVISIONED' AND transaction_id IS NULL "
                + "AND status = 'PENDING'", String.class, event.userId())).contains(walletId.toString());
    }

    @Test
    void redeliveryChangesNothingAndDoesNotCreditTwice() {
        UserRegisteredEvent event = event();
        provisioning.provision(event);

        assertThat(provisioning.provision(event)).isEqualTo(ProvisioningOutcome.ALREADY_PROVISIONED);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.wallets WHERE user_id = ?", Integer.class, event.userId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance FROM wallet.wallets WHERE user_id = ?", BigDecimal.class,
                event.userId())).isEqualByComparingTo("1000.0000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'WALLET_PROVISIONED'", Integer.class, event.userId())).isEqualTo(1);
    }
}
