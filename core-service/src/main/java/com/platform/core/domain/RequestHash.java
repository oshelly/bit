package com.platform.core.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** SHA-256 fingerprint of the canonical request, used to detect Idempotency-Key reuse with a different payload. */
public final class RequestHash {

    private RequestHash() {
    }

    public static String deposit(UUID walletId, Money amount) {
        return sha256("DEPOSIT|" + walletId + "|" + amount.amount().toPlainString() + "|" + amount.currency());
    }

    public static String transfer(UUID sourceWalletId, UUID targetWalletId, Money amount) {
        return sha256("TRANSFER|" + sourceWalletId + "|" + targetWalletId + "|" + amount.amount().toPlainString()
                + "|" + amount.currency());
    }

    public static String paymentRequest(UUID payerId, Money amount, String note) {
        return sha256("PAYMENT_REQUEST|" + payerId + "|" + amount.amount().toPlainString() + "|" + amount.currency()
                + "|" + (note == null ? "" : note));
    }

    public static String reversal(UUID originalTransactionId) {
        return sha256("REVERSAL|" + originalTransactionId);
    }

    private static String sha256(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
