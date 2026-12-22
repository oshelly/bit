package com.platform.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of the history read model, as seen from a single owner wallet, ready to be upserted by history-service
 * without any synchronous call or cross-schema join: the owner user and the resolved counterparty travel in the payload.
 * A transfer yields two of these (one per wallet); the Kafka key is the owner wallet id so each wallet's events are
 * strictly ordered on one partition.
 */
public record HistoryProjectionEvent(UUID ownerUserId, UUID ownerWalletId, UUID transactionId, Instant occurredAt,
                                     BigDecimal amount, String currency, TransactionType transactionType,
                                     TransactionDirection direction, TransactionStatus status,
                                     UUID counterpartyUserId, String counterpartyPhone, String counterpartyFullName,
                                     String failureReason, UUID reversesTransactionId) {

    public HistoryProjectionEvent {
        Objects.requireNonNull(ownerUserId, "ownerUserId");
        Objects.requireNonNull(ownerWalletId, "ownerWalletId");
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(transactionType, "transactionType");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(status, "status");
    }

    /** JSON payload. Free text (the counterparty name) is escaped; everything else is a UUID, an enum or a number. */
    public String toPayload() {
        return "{" + field("ownerUserId", ownerUserId) + "," + field("ownerWalletId", ownerWalletId) + ","
                + field("transactionId", transactionId) + "," + field("occurredAt", occurredAt) + ","
                + field("amount", amount.toPlainString()) + "," + field("currency", currency) + ","
                + field("transactionType", transactionType) + "," + field("direction", direction) + ","
                + field("status", status) + "," + field("counterpartyUserId", counterpartyUserId) + ","
                + field("counterpartyPhone", counterpartyPhone) + ","
                + field("counterpartyFullName", counterpartyFullName) + "," + field("failureReason", failureReason)
                + "," + field("reversesTransactionId", reversesTransactionId) + "}";
    }

    private static String field(String name, Object value) {
        return "\"" + name + "\":" + (value == null ? "null" : "\"" + escape(value.toString()) + "\"");
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            switch (character) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    boolean isControlCharacter = character < 0x20;
                    if (isControlCharacter) {
                        out.append(String.format("\\u%04x", (int) character));
                    } else {
                        out.append(character);
                    }
                }
            }
        }
        return out.toString();
    }
}
