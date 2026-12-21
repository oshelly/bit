package com.platform.core.domain.port;

import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.User;

import java.util.Optional;
import java.util.UUID;

public interface UserStore {

    /** Inserts the user unless the phone number is already registered. Returns true if inserted. */
    boolean insertIfAbsent(User user);

    Optional<User> findById(UUID userId);

    Optional<User> findByPhone(PhoneNumber phoneNumber);
}
