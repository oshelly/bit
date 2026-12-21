package com.platform.core.api.dto;

import com.platform.core.service.LoginResult;

import java.time.Instant;

public record LoginResponse(String token, Instant expiresAt) {

    public static LoginResponse from(LoginResult result) {
        return new LoginResponse(result.token().token(), result.token().expiresAt());
    }
}
