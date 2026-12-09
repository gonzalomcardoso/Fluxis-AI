package com.fluxisai.gmail;

import com.fluxisai.audit.AuditEventService;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/**
 * Coordinates remote Google revocation and local credential cleanup.
 */
@Service
public class GmailConnectionService {

    private final ConnectedAccountService connectedAccounts;
    private final GoogleOAuthClient googleOAuthClient;
    private final AuditEventService audit;

    public GmailConnectionService(
            ConnectedAccountService connectedAccounts,
            GoogleOAuthClient googleOAuthClient,
            AuditEventService audit) {
        this.connectedAccounts = connectedAccounts;
        this.googleOAuthClient = googleOAuthClient;
        this.audit = audit;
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
            audit.record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT", details(result));
            return result;
        }

        if (tokens.isEmpty()) {
            result = GmailDisconnectResult.CREDENTIALS_ABSENT;
            cleanupOrThrow(result, null);
        } else {
            result = revoke(tokens.get());
        }

        audit.record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT", details(result));
        return result;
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
