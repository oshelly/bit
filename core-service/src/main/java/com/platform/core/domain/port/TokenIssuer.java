package com.platform.core.domain.port;

import com.platform.core.domain.IssuedToken;

import java.util.UUID;

public interface TokenIssuer {

    /** Issues a signed, expiring access token whose only identity claim is the opaque user id. */
    IssuedToken issue(UUID userId);
}
