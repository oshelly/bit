package com.platform.identity.api.security;

import com.platform.identity.domain.exception.UnauthorizedException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** The authenticated user, taken from the verified JWT subject. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static UUID id(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (RuntimeException malformedSubject) {
            throw new UnauthorizedException();
        }
    }
}
