package com.platform.identity.domain.port;

import com.platform.identity.domain.IssuedToken;

import java.util.UUID;

public interface TokenIssuer {

    /** Issues a signed, expiring access token whose only identity claim is the opaque user id. */
    IssuedToken issue(UUID userId);
}
