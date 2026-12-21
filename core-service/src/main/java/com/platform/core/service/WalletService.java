package com.platform.core.service;

import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.WalletStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.util.UUID;

/**
 * Wallet access. There is no public creation path: a wallet is created only as part of user registration, inside the
 * registration transaction, so every customer wallet has exactly one owner.
 */
@Service
public class WalletService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WalletService.class);

    private final WalletStore wallets;

    public WalletService(WalletStore wallets) {
        this.wallets = wallets;
    }

    /** Must run inside the caller's transaction; a user owns at most one wallet, so a repeat call returns the existing one. */
    Wallet createWalletForUser(UUID userId, ZoneId timeZone) {
        Wallet candidate = Wallet.newCustomerWallet(userId, timeZone);
        boolean inserted = wallets.insertIfAbsent(candidate);
        LOGGER.debug("Wallet insert for user {}: inserted={} wallet={} timeZone={}", userId, inserted,
                candidate.walletId(), timeZone);
        return wallets.findByUserId(userId).orElseThrow(() -> ResourceNotFoundException.walletOfUser(userId));
    }

    public Wallet walletOf(UUID userId) {
        Wallet wallet = wallets.findByUserId(userId).orElseThrow(() -> ResourceNotFoundException.walletOfUser(userId));
        LOGGER.debug("Wallet lookup by user: user={} wallet={}", userId, wallet.walletId());
        return wallet;
    }
}
