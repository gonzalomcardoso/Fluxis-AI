package com.fluxisai.gmail;

/** A sync refused before it starts; the controller answers {@code 409}. */
public class GmailSyncUnavailableException extends RuntimeException {

    private final GmailSyncUnavailableReason reason;

    public GmailSyncUnavailableException(GmailSyncUnavailableReason reason) {
        super(reason.message());
        this.reason = reason;
    }

    public GmailSyncUnavailableReason getReason() {
        return reason;
    }
}
