package com.fluxisai.gmail;

/**
 * How a successful Gmail connection relates to the user's previous connection.
 * Recorded in the {@code GMAIL_CONNECT} audit event.
 */
public enum GmailConnectType {
    /** First connection of this Fluxis user. */
    NEW,
    /** The same Google identity connected again after a disconnection. */
    RECONNECTED,
    /** A different Google identity linked to a revoked connection. */
    IDENTITY_CHANGED,
    /** The same Google identity authorized again after REAUTH_REQUIRED. */
    REAUTHORIZED,
    /** The same Google identity authorized again while still connected. */
    RENEWED;

    static GmailConnectType of(ConnectedAccountStatus previousStatus, boolean identityChanged) {
        if (previousStatus == null) {
            return NEW;
        }
        if (identityChanged) {
            return IDENTITY_CHANGED;
        }
        return switch (previousStatus) {
            case REVOKED -> RECONNECTED;
            case REAUTH_REQUIRED -> REAUTHORIZED;
            case CONNECTED -> RENEWED;
        };
    }
}
