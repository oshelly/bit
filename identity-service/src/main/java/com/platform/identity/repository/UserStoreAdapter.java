package com.platform.identity.repository;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import com.platform.identity.domain.port.UserStore;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Translates between the domain {@link User} and its Spring Data row; contains no SQL. */
@Repository
public class UserStoreAdapter implements UserStore {

    private static final int SINGLE_ROW = 1;

    private final UserRepository userRepository;

    public UserStoreAdapter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public boolean insertIfAbsent(User user) {
        int insertedRows = userRepository.insertIfAbsent(user.userId(), user.phoneNumber().value(), user.fullName(),
                user.passwordHash(), user.timeZone().getId(), user.status().name(),
                user.createdAt().atOffset(ZoneOffset.UTC));
        return insertedRows == SINGLE_ROW;
    }

    @Override
    public Optional<User> findById(UUID userId) {
        return userRepository.findById(userId).map(UserStoreAdapter::toDomain);
    }

    @Override
    public Optional<User> findByPhone(PhoneNumber phoneNumber) {
        return userRepository.findByPhoneNumber(phoneNumber.value()).map(UserStoreAdapter::toDomain);
    }

    @Override
    public boolean activateIfProvisioning(UUID userId, Instant activatedAt) {
        int activatedRows = userRepository.activateIfProvisioning(userId, activatedAt.atOffset(ZoneOffset.UTC));
        return activatedRows == SINGLE_ROW;
    }

    private static User toDomain(UserRow row) {
        OffsetDateTime activatedAt = row.activatedAt();
        Instant activatedInstant = activatedAt == null ? null : activatedAt.toInstant();
        return new User(row.userId(), new PhoneNumber(row.phoneNumber()), row.fullName(), row.passwordHash(),
                ZoneId.of(row.timeZone()), UserStatus.valueOf(row.status()), row.createdAt().toInstant(),
                activatedInstant);
    }
}
