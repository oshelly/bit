package com.platform.identity.domain.exception;

/** The caller is authenticated but may not touch this resource (HTTP 403). */
public final class ForbiddenException extends PlatformException {

    public ForbiddenException() {
        super(ErrorCode.ACCESS_DENIED);
    }
}
