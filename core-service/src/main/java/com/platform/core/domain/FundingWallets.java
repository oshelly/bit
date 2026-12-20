package com.platform.core.domain;

import java.util.UUID;

/** Deterministic sharded {@code SYSTEM_FUNDING} wallets used as the counter-party of deposits. */
public final class FundingWallets {

    public static final int COUNT = 16;
    public static final String CUSTOMER_ID_PREFIX = "SYSTEM_FUNDING_";

    private FundingWallets() {
    }

    public static UUID walletIdForShard(int shard) {
        if (shard < 0 || shard >= COUNT) {
            throw new com.platform.core.domain.exception.InvalidRequestException();
        }
        return new UUID(0L, shard);
    }

    public static UUID walletIdFor(UUID targetWalletId) {
        return walletIdForShard(Math.floorMod(targetWalletId.hashCode(), COUNT));
    }

    public static boolean isFundingWalletId(UUID walletId) {
        return walletId.getMostSignificantBits() == 0L
                && walletId.getLeastSignificantBits() >= 0L
                && walletId.getLeastSignificantBits() < COUNT;
    }

    public static boolean isReservedCustomerId(String customerId) {
        return customerId.regionMatches(true, 0, CUSTOMER_ID_PREFIX, 0, CUSTOMER_ID_PREFIX.length());
    }
}
