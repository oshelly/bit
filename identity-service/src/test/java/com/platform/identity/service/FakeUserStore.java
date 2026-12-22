package com.platform.identity.service;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.port.UserStore;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory {@link UserStore} for fast unit tests; mirrors the SQL semantics (unique phone, guarded activation). */
public class FakeUserStore implements UserStore {

    public final Map<UUID, User> users = new LinkedHashMap<>();
    public int activationAttempts;

    @Override
    public boolean insertIfAbsent(User user) {
        if (users.values().stream().anyMatch(u -> u.phoneNumber().equals(user.phoneNumber()))) {
            return false;
        }
        users.put(user.userId(), user);
        return true;
    }

    @Override
    public Optional<User> findById(UUID userId) {
        return Optional.ofNullable(users.get(userId));
    }

    @Override
    public Optional<User> findByPhone(PhoneNumber phoneNumber) {
        return users.values().stream().filter(u -> u.phoneNumber().equals(phoneNumber)).findFirst();
    }

    @Override
    public boolean activateIfProvisioning(UUID userId, Instant activatedAt) {
        activationAttempts++;
        User user = users.get(userId);
        if (user == null || user.status() != com.platform.identity.domain.UserStatus.PROVISIONING) {
            return false;
        }
        users.put(userId, user.activate(activatedAt));
        return true;
    }
}
