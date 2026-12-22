package com.platform.identity.api.dto;

import com.platform.identity.domain.User;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

/** What any authenticated user may learn about another user: nothing beyond who they are and how to reach them. */
@Schema(description = "Public view of another user: only who they are and how to reach them.")
public record UserSearchResponse(
        @Schema(description = "User id.", example = "9c1e4b2a-7d3f-4a86-b5e0-2f8a6c3d1e97") UUID userId,
        @Schema(description = "Full name.", example = "Noam Cohen") String fullName,
        @Schema(description = "International phone number.", example = "+972521234567") String phoneNumber) {

    public static UserSearchResponse from(User user) {
        return new UserSearchResponse(user.userId(), user.fullName(), user.phoneNumber().value());
    }
}
