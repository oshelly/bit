package com.platform.core.api.dto;

import com.platform.core.domain.User;

import java.util.UUID;

public record UserResponse(UUID userId, String phoneNumber, String fullName, String timeZone) {

    public static UserResponse from(User user) {
        return new UserResponse(user.userId(), user.phoneNumber().value(), user.fullName(), user.timeZone().getId());
    }
}
