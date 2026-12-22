package com.platform.core.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * Local read-model row of {@code wallet.user_directory}: the slice of a user's identity that the wallet side needs
 * (phone-number lookup for transfers and payment requests, counter-party names in the history). It is a projection of
 * the {@code identity} data fed by {@link UserRegisteredEvent}; credentials never reach this service.
 */
public record UserDirectoryEntry(UUID userId, PhoneNumber phoneNumber, String fullName, ZoneId timeZone,
                                 Instant syncedAt) {

    public UserDirectoryEntry {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(phoneNumber, "phoneNumber");
        Objects.requireNonNull(fullName, "fullName");
        Objects.requireNonNull(timeZone, "timeZone");
        Objects.requireNonNull(syncedAt, "syncedAt");
    }

    @Override
    public String toString() {
        return "UserDirectoryEntry[userId=" + userId + ", phoneNumber=" + phoneNumber.masked() + "]";
    }
}
