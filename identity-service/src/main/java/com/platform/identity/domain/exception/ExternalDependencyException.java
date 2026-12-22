package com.platform.identity.domain.exception;

public final class ExternalDependencyException extends PlatformException {

    public ExternalDependencyException() {
        super(ErrorCode.EXTERNAL_DEPENDENCY_FAILURE);
    }

    public ExternalDependencyException(Throwable cause) {
        super(ErrorCode.EXTERNAL_DEPENDENCY_FAILURE, cause);
    }

    private ExternalDependencyException(ErrorCode errorCode) {
        super(errorCode);
    }

    private ExternalDependencyException(ErrorCode errorCode, Throwable cause) {
        super(errorCode, cause);
    }

    public static ExternalDependencyException unavailable() {
        return new ExternalDependencyException(ErrorCode.EXTERNAL_DEPENDENCY_UNAVAILABLE);
    }

    public static ExternalDependencyException unavailable(Throwable cause) {
        return new ExternalDependencyException(ErrorCode.EXTERNAL_DEPENDENCY_UNAVAILABLE, cause);
    }
}
