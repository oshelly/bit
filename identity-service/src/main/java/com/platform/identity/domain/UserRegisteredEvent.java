package com.platform.identity.domain;

import java.util.UUID;

/** Announces a new user to the wallet side so it can provision the wallet (published to identity.users.events). */
public record UserRegisteredEvent(UUID userId, String phoneNumber, String fullName, String timeZone) {

    public static UserRegisteredEvent of(User user) {
        return new UserRegisteredEvent(user.userId(), user.phoneNumber().value(), user.fullName(),
                user.timeZone().getId());
    }

    @Override
    public String toString() {
        return "UserRegisteredEvent[userId=" + userId + "]";
    }
}
