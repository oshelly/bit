package com.platform.core.api.dto;

import com.platform.core.domain.User;

import java.util.UUID;

/** What any authenticated user may learn about another user: nothing beyond who they are and how to reach them. */
public record UserSearchResponse(UUID userId, String fullName, String phoneNumber) {

    public static UserSearchResponse from(User user) {
        return new UserSearchResponse(user.userId(), user.fullName(), user.phoneNumber().value());
    }
}
