package com.platform.core.repository;

import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.port.UserDirectoryStore;
import org.springframework.stereotype.Repository;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Translates between {@link UserDirectoryEntry} and its Spring Data row; contains no SQL. */
@Repository
public class UserDirectoryStoreAdapter implements UserDirectoryStore {

    private final UserDirectoryRepository userDirectoryRepository;

    public UserDirectoryStoreAdapter(UserDirectoryRepository userDirectoryRepository) {
        this.userDirectoryRepository = userDirectoryRepository;
    }

    @Override
    public void upsert(UserDirectoryEntry entry) {
        userDirectoryRepository.upsert(entry.userId(), entry.phoneNumber().value(), entry.fullName(),
                entry.timeZone().getId(), entry.syncedAt().atOffset(ZoneOffset.UTC));
    }

    @Override
    public Optional<UserDirectoryEntry> findById(UUID userId) {
        return userDirectoryRepository.findById(userId).map(UserDirectoryStoreAdapter::toDomain);
    }

    @Override
    public Optional<UserDirectoryEntry> findByPhone(PhoneNumber phoneNumber) {
        return userDirectoryRepository.findByPhoneNumber(phoneNumber.value())
                .map(UserDirectoryStoreAdapter::toDomain);
    }

    private static UserDirectoryEntry toDomain(UserDirectoryRow row) {
        return new UserDirectoryEntry(row.userId(), new PhoneNumber(row.phoneNumber()), row.fullName(),
                ZoneId.of(row.timeZone()), row.syncedAt().toInstant());
    }
}
