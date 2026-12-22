package com.platform.core.domain.port;

import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.UserDirectoryEntry;

import java.util.Optional;
import java.util.UUID;

/** Port of the local {@code wallet.user_directory} read model. */
public interface UserDirectoryStore {

    /** Idempotent insert-or-update keyed by {@code user_id}; a redelivered event refreshes {@code synced_at}. */
    void upsert(UserDirectoryEntry entry);

    Optional<UserDirectoryEntry> findById(UUID userId);

    Optional<UserDirectoryEntry> findByPhone(PhoneNumber phoneNumber);
}
