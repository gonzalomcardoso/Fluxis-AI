package com.fluxisai.gmail;

import com.fluxisai.audit.AuditEventService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GmailConnectionServiceTest {

    private ConnectedAccountService connectedAccounts;
    private GoogleOAuthClient googleOAuthClient;
    private AuditEventService audit;
    private GmailSyncDataCleaner syncData;
    private GmailConnectionService service;

    @BeforeEach
    void setUp() {
        connectedAccounts = mock(ConnectedAccountService.class);
        googleOAuthClient = mock(GoogleOAuthClient.class);
        audit = mock(AuditEventService.class);
        syncData = mock(GmailSyncDataCleaner.class);
        service = new GmailConnectionService(connectedAccounts, googleOAuthClient, audit, syncData);
    }
    @Test
    void revokesRefreshTokenAndAlwaysCleansLocally() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.of(tokens("access", "refresh")));

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.REMOTE_REVOCATION_CONFIRMED);

        verify(googleOAuthClient).revokeToken("refresh");
        verify(connectedAccounts).disconnectCurrentUser();
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT",
                java.util.Map.of("result", "REMOTE_REVOCATION_CONFIRMED", "emailRecordsDeleted", 0));
    }

    @Test
    void fallsBackToAccessTokenWhenRefreshTokenIsMissing() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.of(tokens("access", null)));

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.REMOTE_REVOCATION_CONFIRMED);

        verify(googleOAuthClient).revokeToken("access");
        verify(connectedAccounts).disconnectCurrentUser();
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT",
                java.util.Map.of("result", "REMOTE_REVOCATION_CONFIRMED", "emailRecordsDeleted", 0));
    }

    @Test
    void remoteRevocationFailureDoesNotPreventLocalCleanup() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.of(tokens("access", "refresh")));
        doThrow(new GoogleOAuthException(GoogleOAuthErrorCode.UPSTREAM_ERROR, "revocation failed"))
                .when(googleOAuthClient).revokeToken("refresh");

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.REMOTE_REVOCATION_UNCONFIRMED);

        verify(connectedAccounts).disconnectCurrentUser();
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT",
                java.util.Map.of("result", "REMOTE_REVOCATION_UNCONFIRMED", "emailRecordsDeleted", 0));
    }

    @Test
    void missingConnectionStillRunsLocalCleanup() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.empty());

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.CREDENTIALS_ABSENT);

        verify(googleOAuthClient, never()).revokeToken(org.mockito.ArgumentMatchers.anyString());
        verify(connectedAccounts).disconnectCurrentUser();
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT",
                java.util.Map.of("result", "CREDENTIALS_ABSENT", "emailRecordsDeleted", 0));
    }

    @Test
    void tokenReadFailureStillRunsLocalCleanup() {
        when(connectedAccounts.currentUserTokens()).thenThrow(new IllegalStateException("token read failed"));

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.CREDENTIAL_READ_ERROR);

        verify(connectedAccounts).disconnectCurrentUser();
        // Since it's a RuntimeException, it logs the failure
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT",
                java.util.Map.of("result", "CREDENTIAL_READ_ERROR", "emailRecordsDeleted", 0));
    }

    @Test
    void invalidTokenIsReportedAsAlreadyRevokedAndStillCleansLocally() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.of(tokens("access", "refresh")));
        doThrow(new GoogleOAuthException(GoogleOAuthErrorCode.INVALID_TOKEN, "already revoked"))
                .when(googleOAuthClient).revokeToken("refresh");

        assertThat(service.disconnectCurrentUser())
                .isEqualTo(GmailDisconnectResult.TOKEN_ALREADY_REVOKED);
        verify(connectedAccounts).disconnectCurrentUser();
    }

    @Test
    void cleanupFailureIsNotHidden() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.empty());
        RuntimeException failure = new IllegalStateException("cleanup failure");
        doThrow(failure).when(connectedAccounts).disconnectCurrentUser();

        assertThatThrownBy(service::disconnectCurrentUser).isSameAs(failure);
        verify(audit).record("GMAIL_DISCONNECT", "GMAIL", null, "DISCONNECT_FAILED",
                java.util.Map.of("result", "CREDENTIALS_ABSENT"));
    }

    @Test
    void preservesInterruptedStatusWhenRemoteRevocationIsInterrupted() {
        when(connectedAccounts.currentUserTokens()).thenReturn(Optional.of(tokens("access", "refresh")));
        doThrow(new RuntimeException(new InterruptedException("interrupted")))
                .when(googleOAuthClient).revokeToken("refresh");

        try {
            assertThat(service.disconnectCurrentUser())
                    .isEqualTo(GmailDisconnectResult.REMOTE_REVOCATION_UNCONFIRMED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private OAuthTokens tokens(String accessToken, String refreshToken) {
        return new OAuthTokens(
                accessToken,
                refreshToken,
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1),
                List.of(GmailOAuthScopes.GMAIL_METADATA));
    }
}
