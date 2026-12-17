package com.fluxisai.gmail;

/**
 * Stable classification of a failed Gmail API call. Never carries Google's message.
 */
public enum GmailApiErrorCode {
    /** {@code 401}: the access token is not valid (expired or revoked). */
    UNAUTHORIZED,
    /** {@code 404}: message gone, or {@code startHistoryId} too old for history. */
    NOT_FOUND,
    /** {@code 429}, or {@code 403} with a rate-limit reason. */
    RATE_LIMITED,
    /** {@code 403} for any other reason (for example a missing scope). */
    FORBIDDEN,
    /** {@code 400 failedPrecondition}: typically an account without a Gmail mailbox. */
    FAILED_PRECONDITION,
    /** Any other {@code 4xx}. */
    BAD_REQUEST,
    /** {@code 5xx}. */
    UPSTREAM_ERROR,
    NETWORK_ERROR,
    INVALID_RESPONSE
}
