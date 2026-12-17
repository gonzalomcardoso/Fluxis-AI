package com.fluxisai.gmail;

/**
 * A failed Gmail API call. The message is built from the operation name, the HTTP status
 * and the error code only: never tokens, message ids, headers or response bodies.
 */
public class GmailApiException extends RuntimeException {

    private final GmailApiErrorCode errorCode;

    public GmailApiException(GmailApiErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public GmailApiErrorCode getErrorCode() {
        return errorCode;
    }
}
