package com.platform.core.domain;

import java.util.UUID;

/** Deterministic sharded {@code SYSTEM_FUNDING} wallets used as the counter-party of deposits. */
public final class FundingWallets {

    public static final int COUNT = 16;

    private FundingWallets() {
    }

    public static UUID walletIdForShard(int shard) {
        boolean isShardOutOfRange = shard < 0 || shard >= COUNT;
        if (isShardOutOfRange) {
            throw new com.platform.core.domain.exception.InvalidRequestException();
        }
        return new UUID(0L, shard);
    }

    public static UUID walletIdFor(UUID targetWalletId) {
        return walletIdForShard(Math.floorMod(targetWalletId.hashCode(), COUNT));
    }

    public static boolean isFundingWalletId(UUID walletId) {
        long shard = walletId.getLeastSignificantBits();
        boolean hasFundingPrefix = walletId.getMostSignificantBits() == 0L;
        boolean isShardInRange = shard >= 0L && shard < COUNT;
        return hasFundingPrefix && isShardInRange;
    }
}
