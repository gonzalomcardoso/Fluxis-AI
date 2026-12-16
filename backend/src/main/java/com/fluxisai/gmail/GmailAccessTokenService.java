package com.fluxisai.gmail;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import com.fluxisai.common.security.CurrentUser;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Access tokens for the Gmail sync (Day 17, section 6).
 *
 * <p>Refresh happens only inside a sync, when the stored token is about to expire or Gmail
 * answers {@code 401}: there is no scheduled refresh. The connection row is locked during
 * the refresh, so two runs cannot overwrite each other's tokens. Token values never leave
 * the backend and never reach a log.</p>
 */
@Service
public class GmailAccessTokenService {

    private final ConnectedAccountRepository accounts;
    private final TokenEncryptionService encryption;
    private final GoogleOAuthClient googleOAuthClient;
    private final CurrentUser currentUser;
    private final Clock clock;

    public GmailAccessTokenService(
            ConnectedAccountRepository accounts,
            TokenEncryptionService encryption,
            GoogleOAuthClient googleOAuthClient,
            CurrentUser currentUser,
            @Qualifier("gmailOAuthClock") Clock clock) {
        this.accounts = accounts;
        this.encryption = encryption;
        this.googleOAuthClient = googleOAuthClient;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    /** The stored access token of the current user's connection, if it is {@code CONNECTED}. */
    @Transactional(readOnly = true)
    public Optional<String> currentAccessToken(UUID connectedAccountId) {
        return accounts.findById(connectedAccountId)
                .filter(account -> account.getUserId().equals(currentUser.id()))
                .filter(account -> account.getStatus() == ConnectedAccountStatus.CONNECTED)
                .filter(account -> account.getAccessTokenEncrypted() != null)
                .map(account -> encryption.decrypt(
                        account.getAccessTokenEncrypted(),
                        account.getEncryptionKeyVersion(),
                        ConnectedAccountService.associatedData(account.getUserId(), account.getProviderAccountId())));
    }

    /**
     * Gets a new access token from Google with the stored refresh token.
     *
     * <p>Never throws for a Google answer: the outcome says what happened, so that the
     * switch to {@code REAUTH_REQUIRED} is committed even though the sync then fails.</p>
     *
     * @param staleAccessToken the token the caller saw fail or expire; if the row already
     *                         holds a different, still valid token (another run refreshed
     *                         it), that one is returned without calling Google
     */
    @Transactional
    public TokenRefreshOutcome refresh(UUID connectedAccountId, String staleAccessToken) {
        Optional<ConnectedAccount> locked = accounts.findForUpdate(connectedAccountId, currentUser.id());
        if (locked.isEmpty() || locked.get().getStatus() == ConnectedAccountStatus.REVOKED) {
            return TokenRefreshOutcome.notConnected();
        }
        ConnectedAccount account = locked.get();
        if (account.getStatus() == ConnectedAccountStatus.REAUTH_REQUIRED) {
            return TokenRefreshOutcome.reauthRequired();
        }
        String associatedData = ConnectedAccountService.associatedData(account.getUserId(), account.getProviderAccountId());

        OffsetDateTime now = OffsetDateTime.now(clock);
        if (account.getAccessTokenEncrypted() != null
                && account.getTokenExpiresAt() != null
                && account.getTokenExpiresAt().isAfter(now.plusSeconds(60))) {
            String stored = encryption.decrypt(account.getAccessTokenEncrypted(), account.getEncryptionKeyVersion(), associatedData);
            if (!stored.equals(staleAccessToken)) {
                return TokenRefreshOutcome.refreshed(stored);
            }
        }

        if (account.getRefreshTokenEncrypted() == null) {
            // Nothing to refresh with: the user has to authorize again.
            account.requireReauthorization();
            accounts.save(account);
            return TokenRefreshOutcome.reauthRequired();
        }
        String refreshToken = encryption.decrypt(
                account.getRefreshTokenEncrypted(), account.getEncryptionKeyVersion(), associatedData);

        GoogleOAuthTokens tokens;
        try {
            tokens = googleOAuthClient.refreshAccessToken(refreshToken);
        } catch (GoogleOAuthException exception) {
            if (exception.getErrorCode() == GoogleOAuthErrorCode.INVALID_GRANT) {
                account.requireReauthorization();
                accounts.save(account);
                return TokenRefreshOutcome.reauthRequired();
            }
            return TokenRefreshOutcome.failed(switch (exception.getErrorCode()) {
                case RATE_LIMITED, UPSTREAM_ERROR, NETWORK_ERROR -> "TOKEN_REFRESH_UNAVAILABLE";
                default -> "TOKEN_REFRESH_FAILED";
            });
        }

        String newRefreshToken = tokens.refreshToken() != null && !tokens.refreshToken().isBlank()
                ? tokens.refreshToken()
                : refreshToken;
        account.refreshTokens(
                encryption.encrypt(tokens.accessToken(), associatedData),
                encryption.encrypt(newRefreshToken, associatedData),
                tokens.expiresAt(),
                encryption.keyVersion());
        accounts.save(account);
        return TokenRefreshOutcome.refreshed(tokens.accessToken());
    }

    /** Result of {@link #refresh}. {@link #toString()} never prints the token. */
    public record TokenRefreshOutcome(Kind kind, String accessToken, String errorCode) {

        public enum Kind { REFRESHED, REAUTH_REQUIRED, NOT_CONNECTED, FAILED }

        static TokenRefreshOutcome refreshed(String accessToken) {
            return new TokenRefreshOutcome(Kind.REFRESHED, accessToken, null);
        }

        static TokenRefreshOutcome reauthRequired() {
            return new TokenRefreshOutcome(Kind.REAUTH_REQUIRED, null, "REAUTH_REQUIRED");
        }

        static TokenRefreshOutcome notConnected() {
            return new TokenRefreshOutcome(Kind.NOT_CONNECTED, null, "NOT_CONNECTED");
        }

        static TokenRefreshOutcome failed(String errorCode) {
            return new TokenRefreshOutcome(Kind.FAILED, null, errorCode);
        }

        @Override
        public String toString() {
            return "TokenRefreshOutcome[kind=%s, errorCode=%s]".formatted(kind, errorCode);
        }
    }
}
