package com.platform.core.service;

import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.UserRegisteredEvent;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletProvisionedEvent;
import com.platform.core.domain.WalletProvisioningSettings;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Wallet side of the user provisioning saga. For one {@link UserRegisteredEvent}, a single ACID transaction upserts
 * the {@code user_directory} row, creates the CUSTOMER ILS wallet, credits the onboarding balance from a
 * SYSTEM_FUNDING shard (double-entry ledger) and appends a {@link WalletProvisionedEvent} to the outbox. Redelivery is
 * harmless: the wallet insert is {@code ON CONFLICT DO NOTHING}, so an existing wallet means a no-op (no second credit,
 * no second event). Kafka is never touched here; the {@code OutboxSweeper} publishes the event after the commit.
 */
@Service
public class WalletProvisioningService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WalletProvisioningService.class);

    private final UserDirectoryStore directory;
    private final WalletStore wallets;
    private final DepositService deposits;
    private final OutboxStore outbox;
    private final WalletProvisioningSettings settings;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;
    private final Clock clock;

    public WalletProvisioningService(UserDirectoryStore directory, WalletStore wallets, DepositService deposits,
                                     OutboxStore outbox, WalletProvisioningSettings settings,
                                     TransactionTemplate transactionTemplate, DomainMetrics metrics, Clock clock) {
        this.directory = directory;
        this.wallets = wallets;
        this.deposits = deposits;
        this.outbox = outbox;
        this.settings = settings;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
        this.clock = clock;
    }

    public ProvisioningOutcome provision(UserRegisteredEvent event) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.WALLET_PROVISIONING.name(),
                "step", "PROVISION", "user_id", String.valueOf(event.userId())))) {
            LOGGER.debug("Provisioning requested: user={} phone={} timeZone={}", event.userId(),
                    event.phoneNumber().masked(), event.timeZone());
            ProvisioningOutcome outcome = transactionTemplate.execute(status -> doProvision(event));
            metrics.recordProvisioning(outcome);
            LOGGER.info("Wallet provisioning for user {} finished: {}", event.userId(), outcome);
            return outcome;
        } catch (RuntimeException e) {
            metrics.recordProvisioning(ProvisioningOutcome.FAILURE);
            throw e;
        }
    }

    private ProvisioningOutcome doProvision(UserRegisteredEvent event) {
        UUID userId = event.userId();
        directory.upsert(new UserDirectoryEntry(userId, event.phoneNumber(), event.fullName(), event.timeZone(),
                clock.instant()));
        LOGGER.debug("Directory row upserted for user {}", userId);

        Wallet candidate = Wallet.newCustomerWallet(userId, event.timeZone());
        if (!wallets.insertIfAbsent(candidate)) {
            LOGGER.debug("Wallet of user {} already exists: duplicate delivery, nothing more to do", userId);
            return ProvisioningOutcome.ALREADY_PROVISIONED;
        }
        LOGGER.debug("Wallet {} created for user {}", candidate.walletId(), userId);

        if (settings.hasInitialCredit()) {
            // Joins this transaction (REQUIRED): the credit, ledger entries and DEPOSIT_CREATED event commit together.
            deposits.deposit(candidate.walletId(), settings.initialBalance(), "registration-credit:" + userId);
            LOGGER.debug("Onboarding credit of {} applied to wallet {}", settings.initialBalance().amount().toPlainString(),
                    candidate.walletId());
        }

        Wallet provisioned = wallets.findByUserId(userId).orElseThrow(() -> ResourceNotFoundException.walletOfUser(userId));
        WalletProvisionedEvent provisionedEvent =
                new WalletProvisionedEvent(userId, provisioned.walletId(), clock.instant());
        outbox.append(new OutboxEvent(UUID.randomUUID(), userId, null, OutboxEvent.WALLET_PROVISIONED,
                provisionedEvent.toPayload(), LogContext.getTid()));
        LOGGER.debug("{} outbox event appended for user {}", OutboxEvent.WALLET_PROVISIONED, userId);
        return ProvisioningOutcome.PROVISIONED;
    }
}
