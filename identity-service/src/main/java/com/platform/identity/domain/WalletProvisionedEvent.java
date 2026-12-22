package com.platform.identity.domain;

import java.util.UUID;

/** Confirmation from the wallet side (topic wallet.lifecycle.events) that the user's wallet exists. */
public record WalletProvisionedEvent(UUID userId, UUID walletId) {

    public static final String EVENT_TYPE = "WALLET_PROVISIONED";
}
