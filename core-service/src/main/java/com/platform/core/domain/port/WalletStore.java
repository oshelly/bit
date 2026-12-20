package com.platform.core.domain.port;

import com.platform.core.domain.Money;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;

import java.util.Optional;
import java.util.UUID;

public interface WalletStore {

    /** Inserts the wallet unless {@code (customer_id, currency)} already exists. Returns true if inserted. */
    boolean insertIfAbsent(Wallet wallet);

    Optional<Wallet> findByCustomerIdAndCurrency(String customerId, String currency);

    Optional<Wallet> findById(UUID walletId);

    /** Existence and type check that does not load the entity into the persistence context (no stale reads before locking). */
    Optional<WalletType> findTypeById(UUID walletId);

    /** Loads the wallet with {@code SELECT ... FOR UPDATE}. */
    Optional<Wallet> findByIdForUpdate(UUID walletId);

    /** Locks all given wallets with one {@code SELECT ... ORDER BY wallet_id ASC FOR UPDATE} (deadlock-free ordering). */
    java.util.List<Wallet> findAllByIdForUpdate(java.util.List<UUID> walletIds);

    /** Persists the balance of a wallet previously loaded with {@link #findByIdForUpdate}. */
    void saveBalance(Wallet lockedWallet);

    /**
     * Lock-free clearing-account debit: one atomic {@code UPDATE ... SET balance = balance - :amount}
     * with no explicit {@code FOR UPDATE}. Returns the balance after the update.
     */
    Money debitFundingWallet(UUID fundingWalletId, Money amount);
}
