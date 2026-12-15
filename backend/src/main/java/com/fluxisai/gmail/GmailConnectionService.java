package com.fluxisai.gmail;

import com.fluxisai.audit.AuditEventService;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates remote Google revocation and local credential cleanup.
 */
@Service
public class GmailConnectionService {

    private static final Logger LOGGER = LoggerFactory.getLogger(GmailConnectionService.class);

    private final ConnectedAccountService connectedAccounts;
    private final GoogleOAuthClient googleOAuthClient;
    private final AuditEventService audit;
    private final GmailSyncDataCleaner syncData;

    public GmailConnectionService(
            ConnectedAccountService connectedAccounts,
            GoogleOAuthClient googleOAuthClient,
            AuditEventService audit,
            GmailSyncDataCleaner syncData) {
        this.connectedAccounts = connectedAccounts;
        this.googleOAuthClient = googleOAuthClient;
        this.audit = audit;
        this.syncData = syncData;
    }

    public GmailDisconnectResult disconnectCurrentUser() {
        GmailDisconnectResult result;
        Optional<OAuthTokens> tokens;
        try {
            tokens = connectedAccounts.currentUserTokens();
        } catch (RuntimeException exception) {
            restoreInterruptIfNeeded(exception);
            result = GmailDisconnectResult.CREDENTIAL_READ_ERROR;
            cleanupOrThrow(result, exception);
            audit.record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT", disconnectDetails(result));
            return result;
        }

        if (tokens.isEmpty()) {
            result = GmailDisconnectResult.CREDENTIALS_ABSENT;
            cleanupOrThrow(result, null);
        } else {
            result = revoke(tokens.get());
        }

        audit.record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT", disconnectDetails(result));
        return result;
    }

    /**
     * D2-A, after the local credential cleanup: the synced metadata of the connection is
     * deleted. A failure here does not undo the disconnect: the records stay hidden
     * ({@code REVOKED}) and the next connection deletes them before anything is shown.
     */
    private Map<String, Object> disconnectDetails(GmailDisconnectResult result) {
        Map<String, Object> details = new LinkedHashMap<>(details(result));
        try {
            Optional<UUID> connectionId = connectedAccounts.currentUserConnectionId();
            details.put("emailRecordsDeleted", connectionId.map(syncData::deleteForConnection).orElse(0));
        } catch (RuntimeException exception) {
            restoreInterruptIfNeeded(exception);
            LOGGER.warn("Gmail disconnect: synced metadata could not be deleted ({})", exception.getClass().getSimpleName());
            details.put("emailRecordsDeletion", "FAILED");
        }
        return details;
    }

    private GmailDisconnectResult revoke(OAuthTokens tokens) {
        String token = tokens.refreshToken() != null && !tokens.refreshToken().isBlank()
                ? tokens.refreshToken()
                : tokens.accessToken();
        GmailDisconnectResult result;
        try {
            googleOAuthClient.revokeToken(token);
            result = GmailDisconnectResult.REMOTE_REVOCATION_CONFIRMED;
        } catch (GoogleOAuthException exception) {
            restoreInterruptIfNeeded(exception);
            result = exception.getErrorCode() == GoogleOAuthErrorCode.INVALID_TOKEN
                    ? GmailDisconnectResult.TOKEN_ALREADY_REVOKED
                    : GmailDisconnectResult.REMOTE_REVOCATION_UNCONFIRMED;
            cleanupOrThrow(result, exception);
            return result;
        } catch (RuntimeException exception) {
            restoreInterruptIfNeeded(exception);
            result = GmailDisconnectResult.REMOTE_REVOCATION_UNCONFIRMED;
            cleanupOrThrow(result, exception);
            return result;
        }
        cleanupOrThrow(result, null);
        return result;
    }

    private void cleanupOrThrow(GmailDisconnectResult result, RuntimeException primaryFailure) {
        try {
            connectedAccounts.disconnectCurrentUser();
        } catch (RuntimeException cleanupFailure) {
            audit.record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT_FAILED", details(result));
            restoreInterruptIfNeeded(cleanupFailure);
            if (primaryFailure != null) {
                cleanupFailure.addSuppressed(primaryFailure);
            }
            throw cleanupFailure;
        }
    }

    private Map<String, Object> details(GmailDisconnectResult result) {
        return Map.of("result", result.name());
    }

    private void restoreInterruptIfNeeded(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return;
            }
            current = current.getCause();
        }
    }
}
