package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fluxisai.audit.AuditEventService;
import com.fluxisai.common.error.ConflictException;
import com.fluxisai.common.security.CurrentUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ConnectedAccountServiceTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final OffsetDateTime EXPIRES_AT = OffsetDateTime.of(
            2026, 11, 22, 12, 0, 0, 0, ZoneOffset.UTC);

    private final UUID userId = UUID.randomUUID();
    private ConnectedAccountRepository accounts;
    private TokenEncryptionService encryption;
    private CurrentUser currentUser;
    private AuditEventService audit;
    private GmailSyncDataCleaner syncData;
    private ConnectedAccountService service;

    @BeforeEach
    void setUp() {
        accounts = mock(ConnectedAccountRepository.class);
        encryption = new TokenEncryptionService(KEY, 1);
        currentUser = mock(CurrentUser.class);
        audit = mock(AuditEventService.class);
        syncData = mock(GmailSyncDataCleaner.class);
        service = new ConnectedAccountService(accounts, encryption, currentUser, audit, syncData);
        when(currentUser.id()).thenReturn(userId);
    }

    @Test
    void storesOnlyEncryptedOAuthTokens() {
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.empty());
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        GoogleAccountConnection connection = new GoogleAccountConnection(
                "google-sub-123",
                "person@example.test",
                "plain-access-token",
                "plain-refresh-token",
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE);

        ConnectedAccountResponse response = service.connectCurrentUser(connection);

        ArgumentCaptor<ConnectedAccount> accountCaptor = ArgumentCaptor.forClass(ConnectedAccount.class);
        verify(accounts).save(accountCaptor.capture());
        ConnectedAccount saved = accountCaptor.getValue();
        assertThat(saved.getAccessTokenEncrypted())
                .startsWith("v1:")
                .doesNotContain("plain-access-token");
        assertThat(saved.getRefreshTokenEncrypted())
                .startsWith("v1:")
                .doesNotContain("plain-refresh-token");
        assertThat(saved.getEncryptionKeyVersion()).isEqualTo(1);
        assertThat(response.accountEmail()).isEqualTo("person@example.test");
        assertThat(response.toString()).doesNotContain("plain-access-token").doesNotContain("plain-refresh-token");
    }

    @Test
    void decryptsTokensOnlyForBackendOperations() {
        String associatedData = "fluxis:gmail-oauth:" + userId + ":google-sub-123";
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                encryption.encrypt("plain-access-token", associatedData),
                encryption.encrypt("plain-refresh-token", associatedData),
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));

        OAuthTokens tokens = service.currentUserTokens().orElseThrow();

        assertThat(tokens.accessToken()).isEqualTo("plain-access-token");
        assertThat(tokens.refreshToken()).isEqualTo("plain-refresh-token");
        assertThat(tokens.expiresAt()).isEqualTo(EXPIRES_AT);
        assertThat(tokens.scopes()).containsExactlyElementsOf(GmailOAuthScopes.BASELINE);
    }

    @Test
    void preservesExistingRefreshTokenWhenGoogleOmitsItOnReconnect() {
        String associatedData = "fluxis:gmail-oauth:" + userId + ":google-sub-123";
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                encryption.encrypt("old-access-token", associatedData),
                encryption.encrypt("old-refresh-token", associatedData),
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.connectCurrentUser(new GoogleAccountConnection(
                "google-sub-123",
                "person@example.test",
                "new-access-token",
                null,
                EXPIRES_AT.plusHours(1),
                GmailOAuthScopes.BASELINE));

        OAuthTokens tokens = service.currentUserTokens().orElseThrow();
        assertThat(tokens.accessToken()).isEqualTo("new-access-token");
        assertThat(tokens.refreshToken()).isEqualTo("old-refresh-token");
    }

    @Test
    void disconnectWipesTokensAndMarksAccountRevoked() {
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "encrypted-access",
                "encrypted-refresh",
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.disconnectCurrentUser();

        assertThat(account.getStatus()).isEqualTo(ConnectedAccountStatus.REVOKED);
        assertThat(account.getAccessTokenEncrypted()).isNull();
        assertThat(account.getRefreshTokenEncrypted()).isNull();
        assertThat(account.getRevokedAt()).isNotNull();
    }

    @Test
    void refusesToReplaceAConnectedGoogleIdentity() {
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "encrypted-access",
                null,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));

        assertThatThrownBy(() -> service.connectCurrentUser(new GoogleAccountConnection(
                "different-google-sub",
                "other@example.test",
                "token",
                null,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE)))
                .isInstanceOf(ConflictException.class);
        verify(audit, never()).record(anyString(), anyString(), any(), anyString(), anyMap());
    }

    @Test
    void connectsADifferentGoogleIdentityAfterTheAccountWasRevoked() {
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "encrypted-access",
                "encrypted-refresh",
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        account.revoke();
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ConnectedAccountResponse response = service.connectCurrentUser(new GoogleAccountConnection(
                "different-google-sub",
                "other@example.test",
                "new-access-token",
                "new-refresh-token",
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE));

        assertThat(response.providerAccountId()).isEqualTo("different-google-sub");
        assertThat(response.accountEmail()).isEqualTo("other@example.test");
        assertThat(account.getStatus()).isEqualTo(ConnectedAccountStatus.CONNECTED);
        assertThat(account.getRevokedAt()).isNull();
        OAuthTokens tokens = service.currentUserTokens().orElseThrow();
        assertThat(tokens.accessToken()).isEqualTo("new-access-token");
        assertThat(tokens.refreshToken()).isEqualTo("new-refresh-token");
    }

    @Test
    void refusesToReplaceAGoogleIdentityThatRequiresReauthorization() {
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "encrypted-access",
                null,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        account.requireReauthorization();
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));

        assertThatThrownBy(() -> service.connectCurrentUser(new GoogleAccountConnection(
                "different-google-sub",
                "other@example.test",
                "token",
                null,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE)))
                .isInstanceOf(ConflictException.class);
        assertThat(account.getProviderAccountId()).isEqualTo("google-sub-123");
        assertThat(account.getStatus()).isEqualTo(ConnectedAccountStatus.REAUTH_REQUIRED);
        verify(audit, never()).record(anyString(), anyString(), any(), anyString(), anyMap());
    }

    @Test
    void entityRefusesToReplaceIdentityUnlessRevoked() {
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "encrypted-access",
                null,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);

        assertThatThrownBy(() -> account.replaceRevokedIdentity("different-google-sub"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(account.getProviderAccountId()).isEqualTo("google-sub-123");
    }

    @Test
    void marksConnectedAccountAsReauthRequiredAndClearsCredentials() {
        String associatedData = "fluxis:gmail-oauth:" + userId + ":google-sub-123";
        ConnectedAccount account = new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                encryption.encrypt("access", associatedData),
                encryption.encrypt("refresh", associatedData),
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.requireReauthorizationForCurrentUser();

        assertThat(account.getStatus()).isEqualTo(ConnectedAccountStatus.REAUTH_REQUIRED);
        assertThat(account.getAccessTokenEncrypted()).isNull();
        assertThat(account.getRefreshTokenEncrypted()).isNull();
        assertThat(account.getTokenExpiresAt()).isNull();
        assertThat(account.getRevokedAt()).isNull();
    }

    @Test
    void recordsConnectAuditEventWithoutIdentityOrCredentials() {
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.empty());
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.connectCurrentUser(new GoogleAccountConnection(
                "google-sub-123",
                "person@example.test",
                "plain-access-token",
                "plain-refresh-token",
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE));

        Map<String, Object> details = recordedConnectDetails();
        assertThat(details)
                .containsOnlyKeys("connection", "previousStatus", "grantedScopes", "refreshTokenStored")
                .containsEntry("connection", "NEW")
                .containsEntry("previousStatus", "NONE")
                .containsEntry("grantedScopes", GmailOAuthScopes.BASELINE)
                .containsEntry("refreshTokenStored", true);
        assertThat(details.toString()).doesNotContain(
                "google-sub-123", "person@example.test", "plain-access-token", "plain-refresh-token", "v1:");
    }

    @Test
    void connectAuditEventMarksTheSameIdentityReconnectingAfterRevocation() {
        ConnectedAccount account = connectedAccount("google-sub-123");
        account.revoke();
        stubExisting(account);

        service.connectCurrentUser(connection("google-sub-123", "new-refresh-token"));

        assertThat(recordedConnectDetails())
                .containsEntry("connection", "RECONNECTED")
                .containsEntry("previousStatus", "REVOKED");
    }

    @Test
    void connectAuditEventMarksADifferentIdentityAfterRevocation() {
        ConnectedAccount account = connectedAccount("google-sub-123");
        account.revoke();
        stubExisting(account);

        service.connectCurrentUser(connection("different-google-sub", "new-refresh-token"));

        assertThat(recordedConnectDetails())
                .containsEntry("connection", "IDENTITY_CHANGED")
                .containsEntry("previousStatus", "REVOKED");
    }

    @Test
    void connectAuditEventMarksAReauthorization() {
        ConnectedAccount account = connectedAccount("google-sub-123");
        account.requireReauthorization();
        stubExisting(account);

        service.connectCurrentUser(connection("google-sub-123", null));

        assertThat(recordedConnectDetails())
                .containsEntry("connection", "REAUTHORIZED")
                .containsEntry("previousStatus", "REAUTH_REQUIRED")
                .containsEntry("refreshTokenStored", false);
    }

    @Test
    void connectAuditEventMarksARenewalWhileConnected() {
        stubExisting(connectedAccount("google-sub-123"));

        service.connectCurrentUser(connection("google-sub-123", "new-refresh-token"));

        assertThat(recordedConnectDetails())
                .containsEntry("connection", "RENEWED")
                .containsEntry("previousStatus", "CONNECTED");
    }

    @Test
    void responseExposesEveryFieldOnlyWhileConnected() {
        ConnectedAccount account = connectedAccount("google-sub-123");

        ConnectedAccountResponse response = ConnectedAccountResponse.from(account);

        assertThat(response.status()).isEqualTo(ConnectedAccountStatus.CONNECTED);
        assertThat(response.providerAccountId()).isEqualTo("google-sub-123");
        assertThat(response.accountEmail()).isEqualTo("person@example.test");
        assertThat(response.grantedScopes()).isEqualTo(GmailOAuthScopes.BASELINE);
        assertThat(response.tokenExpiresAt()).isEqualTo(EXPIRES_AT);
        assertThat(response.connectedAt()).isNotNull();
    }

    @Test
    void reauthRequiredResponseKeepsOnlyTheAccountEmail() {
        ConnectedAccount account = connectedAccount("google-sub-123");
        account.requireReauthorization();

        ConnectedAccountResponse response = ConnectedAccountResponse.from(account);

        assertThat(response.status()).isEqualTo(ConnectedAccountStatus.REAUTH_REQUIRED);
        assertThat(response.accountEmail()).isEqualTo("person@example.test");
        assertThat(response.providerAccountId()).isNull();
        assertThat(response.grantedScopes()).isNull();
        assertThat(response.tokenExpiresAt()).isNull();
    }

    @Test
    void revokedResponseExposesNoIdentityData() {
        ConnectedAccount account = connectedAccount("google-sub-123");
        account.revoke();

        ConnectedAccountResponse response = ConnectedAccountResponse.from(account);

        assertThat(response.status()).isEqualTo(ConnectedAccountStatus.REVOKED);
        assertThat(response.providerAccountId()).isNull();
        assertThat(response.accountEmail()).isNull();
        assertThat(response.grantedScopes()).isNull();
        assertThat(response.tokenExpiresAt()).isNull();
        assertThat(response.provider()).isEqualTo(ConnectedAccountProvider.GOOGLE);
        assertThat(response.connectedAt()).isNotNull();
    }

    private ConnectedAccount connectedAccount(String providerAccountId) {
        String associatedData = "fluxis:gmail-oauth:" + userId + ":" + providerAccountId;
        return new ConnectedAccount(
                userId,
                ConnectedAccountProvider.GOOGLE,
                providerAccountId,
                "person@example.test",
                encryption.encrypt("old-access-token", associatedData),
                encryption.encrypt("old-refresh-token", associatedData),
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE,
                1);
    }

    private void stubExisting(ConnectedAccount account) {
        when(accounts.findByUserIdAndProvider(userId, ConnectedAccountProvider.GOOGLE))
                .thenReturn(Optional.of(account));
        when(accounts.save(any(ConnectedAccount.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private GoogleAccountConnection connection(String providerAccountId, String refreshToken) {
        return new GoogleAccountConnection(
                providerAccountId,
                "person@example.test",
                "new-access-token",
                refreshToken,
                EXPIRES_AT,
                GmailOAuthScopes.BASELINE);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> recordedConnectDetails() {
        ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq("GMAIL_CONNECT"), eq("GMAIL"), any(), eq("CONNECT"), details.capture());
        return details.getValue();
    }
}

