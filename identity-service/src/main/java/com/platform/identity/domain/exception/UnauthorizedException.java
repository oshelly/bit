package com.platform.identity.domain.exception;

/** Missing or invalid credentials (HTTP 401). The message is deliberately identical for every cause. */
public final class UnauthorizedException extends PlatformException {

    public UnauthorizedException() {
        super(ErrorCode.AUTHENTICATION_FAILED);
    }
}
