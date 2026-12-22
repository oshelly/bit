package com.platform.identity.domain;

import java.time.Instant;

/** An access token and the instant it stops being valid. */
public record IssuedToken(String token, Instant expiresAt) {

    /** The token is a bearer credential: never print it. */
    @Override
    public String toString() {
        return "IssuedToken[expiresAt=" + expiresAt + "]";
    }
}
