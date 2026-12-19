package com.platform.core.domain.exception;

public final class ResourceNotFoundException extends PlatformException {

    public ResourceNotFoundException() {
        super(ErrorCode.RESOURCE_NOT_FOUND);
    }

    public ResourceNotFoundException(Throwable cause) {
        super(ErrorCode.RESOURCE_NOT_FOUND, cause);
    }
}
