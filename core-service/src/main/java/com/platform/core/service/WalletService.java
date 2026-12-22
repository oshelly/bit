package com.platform.core.service;

import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.WalletStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Wallet access. There is no public creation path: a wallet is created only by {@link WalletProvisioningService} when the
 * saga consumes a {@code UserRegisteredEvent}, so every customer wallet has exactly one owner. Until then {@link #walletOf} is a 404.
 */
@Service
public class WalletService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WalletService.class);

    private final WalletStore wallets;

    public WalletService(WalletStore wallets) {
        this.wallets = wallets;
    }


    public Wallet walletOf(UUID userId) {
        Wallet wallet = wallets.findByUserId(userId).orElseThrow(() -> ResourceNotFoundException.walletOfUser(userId));
        LOGGER.debug("Wallet lookup by user: user={} wallet={}", userId, wallet.walletId());
        return wallet;
    }
}
