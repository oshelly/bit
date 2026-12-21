package com.platform.core.api;

import com.platform.core.domain.exception.UnauthorizedException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** The authenticated user, taken from the verified JWT subject. */
final class CurrentUser {

    private CurrentUser() {
    }

    static UUID id(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (RuntimeException malformedSubject) {
            throw new UnauthorizedException();
        }
    }
}
