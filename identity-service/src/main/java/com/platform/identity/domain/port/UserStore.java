package com.platform.identity.domain.port;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface UserStore {

    /** Inserts the user unless the phone number is already registered. Returns true if inserted. */
    boolean insertIfAbsent(User user);

    Optional<User> findById(UUID userId);

    Optional<User> findByPhone(PhoneNumber phoneNumber);

    /**
     * Guarded transition {@code PROVISIONING -> ACTIVE} (a single {@code UPDATE ... WHERE status = 'PROVISIONING'}).
     * Returns false when the user is unknown or already active, so redelivery never moves {@code activated_at}.
     */
    boolean activateIfProvisioning(UUID userId, Instant activatedAt);
}
