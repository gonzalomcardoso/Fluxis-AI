package com.fluxisai.gmail;

import java.util.Objects;

import com.fluxisai.common.error.InvalidRequestException;

/**
 * An expected rejection of a Gmail OAuth callback, with a stable reason for the logs.
 *
 * <p>The message must stay safe for logs: no codes, states, tokens or emails.</p>
 */
public class GmailCallbackRejectedException extends InvalidRequestException {

    private final GmailCallbackRejectionReason reason;

    public GmailCallbackRejectedException(GmailCallbackRejectionReason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public GmailCallbackRejectionReason reason() {
        return reason;
    }
}
