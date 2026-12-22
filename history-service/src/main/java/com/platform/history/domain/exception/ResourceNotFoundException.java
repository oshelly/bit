package com.platform.history.domain.exception;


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




    public static ResourceNotFoundException transaction(UUID transactionId) {
        return new ResourceNotFoundException("Transaction " + transactionId + " was not found.", null);
    }

}
