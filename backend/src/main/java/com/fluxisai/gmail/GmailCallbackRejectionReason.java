package com.fluxisai.gmail;

/**
 * Stable reasons for rejecting a Gmail OAuth callback. The codes are written to
 * the logs, so they must stay stable and must never carry request values.
 */
public enum GmailCallbackRejectionReason {
    GOOGLE_ERROR("google_error"),
    MISSING_CODE_OR_STATE("missing_code_or_state"),
    INVALID_OR_CONSUMED_STATE("invalid_or_consumed_state"),
    MISSING_SCOPES("missing_scopes"),
    EMAIL_NOT_VERIFIED("email_not_verified"),
    INVALID_GOOGLE_RESPONSE("invalid_google_response"),
    CONFLICT("conflict"),
    GOOGLE_OAUTH_ERROR("google_oauth_error"),
    INVALID_REQUEST("invalid_request"),
    UNEXPECTED("unexpected");

    private final String code;

    GmailCallbackRejectionReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
