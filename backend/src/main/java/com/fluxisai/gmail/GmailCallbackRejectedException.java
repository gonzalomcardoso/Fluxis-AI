package com.fluxisai.gmail;

import java.util.Objects;
import java.util.Optional;

import com.fluxisai.common.error.InvalidRequestException;

/**
 * An expected rejection of a Gmail OAuth callback, with a stable reason for the logs.
 *
 * <p>The message must stay safe for logs: no codes, states, tokens or emails.</p>
 */
public class GmailCallbackRejectedException extends InvalidRequestException {

    private final GmailCallbackRejectionReason reason;
    private final transient GmailScopeDiagnostics scopes;

    public GmailCallbackRejectedException(GmailCallbackRejectionReason reason, String message) {
        this(reason, message, null);
    }

    public GmailCallbackRejectedException(
            GmailCallbackRejectionReason reason,
            String message,
            GmailScopeDiagnostics scopes) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
        this.scopes = scopes;
    }

    public GmailCallbackRejectionReason reason() {
        return reason;
    }

    /** Scope names for a scope rejection; empty for any other reason. */
    public Optional<GmailScopeDiagnostics> scopes() {
        return Optional.ofNullable(scopes);
    }
}
