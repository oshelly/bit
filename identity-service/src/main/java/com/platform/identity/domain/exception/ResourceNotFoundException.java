package com.platform.identity.domain.exception;

import com.platform.identity.domain.PhoneNumber;

import java.util.UUID;

public final class ResourceNotFoundException extends PlatformException {

    private final String logDetail;

    public ResourceNotFoundException() {
        super(ErrorCode.RESOURCE_NOT_FOUND);
        this.logDetail = null;
    }

    public ResourceNotFoundException(Throwable cause) {
        super(ErrorCode.RESOURCE_NOT_FOUND, cause);
        this.logDetail = null;
    }

    private ResourceNotFoundException(String detail, String logDetail) {
        super(ErrorCode.RESOURCE_NOT_FOUND, detail);
        this.logDetail = logDetail;
    }

    @Override
    public String logDetail() {
        return logDetail == null ? detail() : logDetail;
    }

    public static ResourceNotFoundException user(UUID userId) {
        return new ResourceNotFoundException("User " + userId + " was not found.", null);
    }

    /** The client is told which number was searched (it sent it); the log line only ever carries the masked form. */
    public static ResourceNotFoundException userByPhone(PhoneNumber phoneNumber) {
        return new ResourceNotFoundException("User with phone number " + phoneNumber.value() + " was not found.",
                "User with phone number " + phoneNumber.masked() + " was not found.");
    }
}
