package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fluxisai.PostgreSqlIntegrationTestSupport;
import com.fluxisai.auth.FluxisUserDetails;
import com.fluxisai.user.User;
import com.fluxisai.user.UserRepository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Gmail metadata sync against PostgreSQL (V18) with a fake mailbox. Synthetic data only.
 */
@SpringBootTest(properties = {
        "app.gmail.token-encryption-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "app.gmail.token-encryption-key-version=1",
        "app.gmail.oauth.client-id=test-client-id",
        "app.gmail.oauth.client-secret=test-client-secret",
        "app.gmail.oauth.redirect-uri=http://localhost:8080/api/gmail/oauth/callback",
        "app.gmail.sync.max-messages-per-run=5",
        "app.gmail.sync.page-size=2",
        "app.gmail.sync.retention-days=90",
        "app.gmail.retention-purge.enabled=true"
})
@Import(GmailSyncServiceIT.GmailTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class GmailSyncServiceIT extends PostgreSqlIntegrationTestSupport {

    private static final String SUB = "synthetic-sub-A";
    private static final String OTHER_SUB = "synthetic-sub-B";
    private static final String ACCESS_TOKEN = "SYNTHETIC-ACCESS-1";
    private static final String NEW_ACCESS_TOKEN = "SYNTHETIC-ACCESS-2";
    private static final String REFRESH_TOKEN = "SYNTHETIC-REFRESH-1";
    private static final List<String> SCOPES = List.of(
            "openid", "email", "https://www.googleapis.com/auth/gmail.metadata");

    @Autowired private GmailSyncService syncService;
    @Autowired private GmailConnectionService connectionService;
    @Autowired private ConnectedAccountService connectedAccountService;
    @Autowired private GmailRetentionPurgeJob purgeJob;
    @Autowired private GmailAccessTokenService tokenService;
    @Autowired private GmailApiClient gmailApiClient;
    @Autowired private GoogleOAuthClient googleOAuthClient;
    @Autowired private ConnectedAccountRepository accounts;
    @Autowired private EmailRecordStore records;
    @Autowired private GmailSyncStateStore states;
    @Autowired private TokenEncryptionService encryption;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;

    private FakeGmailApiClient gmail;
    private User user;
    private ConnectedAccount account;

    @BeforeEach
    void setUp() {
        gmail = (FakeGmailApiClient) gmailApiClient;
        gmail.reset();
        gmail.acceptToken(ACCESS_TOKEN);
        reset(googleOAuthClient);
        user = users.saveAndFlush(new User(
                "gmail-sync-it-" + UUID.randomUUID() + "@fluxis.local",
                "Synthetic Gmail Sync User",
                new BCryptPasswordEncoder().encode("synthetic-test-password")));
        FluxisUserDetails principal = FluxisUserDetails.from(user);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        account = connect(SUB, OffsetDateTime.now(ZoneOffset.UTC).plusHours(1));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        users.deleteById(user.getId());
    }

    @Test
    void firstSyncStoresOnlyMetadataOfTheNewestMessagesUpToTheCap() {
        for (int day = 1; day <= 7; day++) {
            gmail.addExisting("m" + day, daysAgo(day));
        }

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.mode()).isEqualTo(GmailSyncMode.FULL);
        assertThat(result.processed()).isEqualTo(5);
        assertThat(result.inserted()).isEqualTo(5);
        assertThat(result.limitReached()).isTrue();
        assertThat(result.storedMessages()).isEqualTo(5);
        assertThat(storedIds()).containsExactly("m1", "m2", "m3", "m4", "m5");

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT gmail_thread_id, from_address, from_name, subject, array_to_string(gmail_label_ids, ',') AS labels
                FROM email_records WHERE connected_account_id = ? AND gmail_message_id = 'm1'
                """, account.getId());
        assertThat(row).containsEntry("gmail_thread_id", "thread-m1")
                .containsEntry("from_address", "sender-m1@example.test")
                .containsEntry("from_name", "Synthetic Sender m1")
                .containsEntry("subject", "Synthetic subject m1")
                .containsEntry("labels", "INBOX,UNREAD");
    }

    @Test
    void repeatedSyncCreatesNoDuplicatesAndReadsNoMessageTwice() {
        gmail.addExisting("m1", daysAgo(1));
        gmail.addExisting("m2", daysAgo(2));
        syncService.syncCurrentUser();
        int metadataCallsAfterFirstRun = gmail.metadataCalls.get();

        GmailSyncResult second = syncService.syncCurrentUser();

        assertThat(second.mode()).isEqualTo(GmailSyncMode.INCREMENTAL);
        assertThat(second.inserted()).isZero();
        assertThat(second.storedMessages()).isEqualTo(2);
        assertThat(gmail.metadataCalls.get()).isEqualTo(metadataCallsAfterFirstRun);
        assertThat(countRows()).isEqualTo(2);
    }

    @Test
    void uniqueConstraintIsTheFinalGuardAgainstDuplicates() {
        NewEmailRecord record = new NewEmailRecord(account.getId(), SUB, "dup-1", "thread-dup-1",
                daysAgo(1), null, null, null, List.of(), OffsetDateTime.now(ZoneOffset.UTC));

        assertThat(records.insertIfAbsent(record)).isTrue();
        assertThat(records.insertIfAbsent(record)).isFalse();
        assertThat(countRows()).isEqualTo(1);
    }

    @Test
    void incrementalSyncImportsNewMessagesAndDeletesMessagesDeletedInGmail() {
        gmail.addExisting("m1", daysAgo(3));
        gmail.addExisting("m2", daysAgo(2));
        syncService.syncCurrentUser();

        gmail.receive("m3", daysAgo(0));
        gmail.delete("m1");
        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.mode()).isEqualTo(GmailSyncMode.INCREMENTAL);
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(result.deleted()).isEqualTo(1);
        assertThat(storedIds()).containsExactlyInAnyOrder("m2", "m3");
        assertThat(states.find(account.getId()).orElseThrow().historyId()).isEqualTo("1002");
    }

    @Test
    void expiredHistoryFallsBackToANewLimitedFullSync() {
        gmail.addExisting("m1", daysAgo(1));
        syncService.syncCurrentUser();
        gmail.expireHistory();
        gmail.addExisting("m2", daysAgo(0));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.mode()).isEqualTo(GmailSyncMode.FULL);
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(result.duplicates()).isEqualTo(1);
        assertThat(lastAuditDetails()).contains("\"historyReset\": true");
    }

    @Test
    void messagesOlderThanTheRetentionWindowAreNeverImported() {
        gmail.addExisting("recent", daysAgo(10));
        gmail.addExisting("old-1", daysAgo(120));
        gmail.addExisting("old-2", daysAgo(150));
        gmail.addExisting("old-3", daysAgo(200));
        gmail.addExisting("old-4", daysAgo(250));
        gmail.addExisting("old-5", daysAgo(300));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(storedIds()).containsExactly("recent");
        assertThat(result.skipped()).isEqualTo(3);
        // Pages of 2: [recent, old-1], [old-2, old-3]. The second page has only old messages,
        // so the run ends there (window reached) although Gmail has more and the cap is 5.
        assertThat(result.processed()).isEqualTo(4);
        assertThat(result.limitReached()).isFalse();
        assertThat(gmail.metadataCalls.get()).isEqualTo(4);
    }

    @Test
    void expiredRecordsAreDeletedAtTheStartOfASyncAndByTheDailyPurge() {
        insertRecord(account.getId(), SUB, "expired-1", daysAgo(100));
        insertRecord(account.getId(), SUB, "kept-1", daysAgo(5));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.expired()).isEqualTo(1);
        assertThat(storedIds()).containsExactly("kept-1");

        insertRecord(account.getId(), SUB, "expired-2", daysAgo(95));
        assertThat(purgeJob.purge()).isEqualTo(1);
        assertThat(storedIds()).containsExactly("kept-1");
    }

    @Test
    void recordsOfAPreviousIdentityAreDeletedAndNeverCounted() {
        insertRecord(account.getId(), OTHER_SUB, "other-identity", daysAgo(1));
        assertThat(records.count(account.getId(), SUB)).isZero();

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.deleted()).isEqualTo(1);
        assertThat(countRows()).isZero();
    }

    @Test
    void expiringAccessTokenIsRefreshedBeforeTheFirstCall() {
        account = updateExpiry(OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(10));
        gmail.rejectToken(ACCESS_TOKEN);
        gmail.acceptToken(NEW_ACCESS_TOKEN);
        when(googleOAuthClient.refreshAccessToken(REFRESH_TOKEN)).thenReturn(new GoogleOAuthTokens(
                NEW_ACCESS_TOKEN, null, OffsetDateTime.now(ZoneOffset.UTC).plusHours(1), SCOPES, "Bearer"));
        gmail.addExisting("m1", daysAgo(1));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        ConnectedAccount reloaded = accounts.findById(account.getId()).orElseThrow();
        assertThat(decrypt(reloaded.getAccessTokenEncrypted())).isEqualTo(NEW_ACCESS_TOKEN);
        // Google sent no new refresh token: the stored one is kept.
        assertThat(decrypt(reloaded.getRefreshTokenEncrypted())).isEqualTo(REFRESH_TOKEN);
        assertThat(reloaded.getAccessTokenEncrypted()).doesNotContain(NEW_ACCESS_TOKEN);
    }

    @Test
    void refreshReusesATokenAnotherRunAlreadyStoredWithoutCallingGoogle() {
        GmailAccessTokenService.TokenRefreshOutcome outcome = tokenService.refresh(account.getId(), "SYNTHETIC-OLDER-TOKEN");

        assertThat(outcome.kind()).isEqualTo(GmailAccessTokenService.TokenRefreshOutcome.Kind.REFRESHED);
        assertThat(outcome.accessToken()).isEqualTo(ACCESS_TOKEN);
        assertThat(outcome.toString()).doesNotContain(ACCESS_TOKEN);
        verify(googleOAuthClient, never()).refreshAccessToken(anyString());
    }

    @Test
    void unauthorizedGmailAnswerRefreshesOnceAndRetries() {
        gmail.rejectToken(ACCESS_TOKEN);
        gmail.acceptToken(NEW_ACCESS_TOKEN);
        when(googleOAuthClient.refreshAccessToken(REFRESH_TOKEN)).thenReturn(new GoogleOAuthTokens(
                NEW_ACCESS_TOKEN, "SYNTHETIC-REFRESH-2", OffsetDateTime.now(ZoneOffset.UTC).plusHours(1), SCOPES, "Bearer"));
        gmail.addExisting("m1", daysAgo(1));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(decrypt(accounts.findById(account.getId()).orElseThrow().getRefreshTokenEncrypted()))
                .isEqualTo("SYNTHETIC-REFRESH-2");
    }

    @Test
    void invalidGrantMovesTheConnectionToReauthRequiredAndKeepsTheRecords() {
        insertRecord(account.getId(), SUB, "kept-1", daysAgo(1));
        gmail.rejectToken(ACCESS_TOKEN);
        when(googleOAuthClient.refreshAccessToken(REFRESH_TOKEN))
                .thenThrow(new GoogleOAuthException(GoogleOAuthErrorCode.INVALID_GRANT, "Google token refresh failed"));

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.errorCode()).isEqualTo("REAUTH_REQUIRED");
        ConnectedAccount reloaded = accounts.findById(account.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ConnectedAccountStatus.REAUTH_REQUIRED);
        assertThat(reloaded.getAccessTokenEncrypted()).isNull();
        assertThat(reloaded.getRefreshTokenEncrypted()).isNull();
        // D2: REAUTH_REQUIRED is not a disconnection.
        assertThat(storedIds()).containsExactly("kept-1");
        assertThat(syncService.currentUserStatus().orElseThrow().storedMessages()).isEqualTo(1);

        assertThatThrownBy(() -> syncService.syncCurrentUser())
                .isInstanceOf(GmailSyncUnavailableException.class)
                .extracting(exception -> ((GmailSyncUnavailableException) exception).getReason())
                .isEqualTo(GmailSyncUnavailableReason.REAUTH_REQUIRED);
    }

    @Test
    void transientGmailFailureKeepsTheStateAndTheHistoryId() {
        gmail.addExisting("m1", daysAgo(1));
        syncService.syncCurrentUser();
        String historyBefore = states.find(account.getId()).orElseThrow().historyId();
        gmail.expireHistory();
        gmail.failListing(GmailApiErrorCode.RATE_LIMITED);

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.errorCode()).isEqualTo("GMAIL_RATE_LIMITED");
        assertThat(accounts.findById(account.getId()).orElseThrow().getStatus()).isEqualTo(ConnectedAccountStatus.CONNECTED);
        GmailSyncStateStore.GmailSyncState state = states.find(account.getId()).orElseThrow();
        assertThat(state.status()).isEqualTo("FAILED");
        assertThat(state.historyId()).isEqualTo(historyBefore);
        assertThat(state.lastErrorCode()).isEqualTo("GMAIL_RATE_LIMITED");
    }

    @Test
    void unreadableMessageIsCountedAsAnErrorAndTheRunContinues() {
        gmail.addExisting("m1", daysAgo(1));
        gmail.addExisting("m2", daysAgo(2));
        gmail.makeUnreadable("m1");

        GmailSyncResult result = syncService.syncCurrentUser();

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.errors()).isEqualTo(1);
        assertThat(storedIds()).containsExactly("m2");
    }

    @Test
    void secondRunIsRefusedWhileOneHoldsTheLease() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        assertThat(states.claim(account.getId(), SUB, now, now.minusMinutes(10))).isPresent();

        assertThatThrownBy(() -> syncService.syncCurrentUser())
                .isInstanceOf(GmailSyncUnavailableException.class)
                .extracting(exception -> ((GmailSyncUnavailableException) exception).getReason())
                .isEqualTo(GmailSyncUnavailableReason.SYNC_IN_PROGRESS);
        assertThat(gmail.listCalls.get()).isZero();
    }

    @Test
    void runLeftRunningByACrashIsTakenOverAfterTheLease() {
        OffsetDateTime longAgo = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(30).truncatedTo(ChronoUnit.MICROS);
        assertThat(states.claim(account.getId(), SUB, longAgo, longAgo.minusMinutes(10))).isPresent();
        gmail.addExisting("m1", daysAgo(1));

        assertThat(syncService.syncCurrentUser().status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void revokedOrMissingConnectionIsRefusedBeforeAnyGoogleCall() {
        jdbc.update("""
                UPDATE connected_accounts SET status = 'REVOKED', revoked_at = now(),
                    access_token_encrypted = NULL, refresh_token_encrypted = NULL, token_expires_at = NULL
                WHERE id = ?
                """, account.getId());

        assertThatThrownBy(() -> syncService.syncCurrentUser())
                .isInstanceOf(GmailSyncUnavailableException.class)
                .extracting(exception -> ((GmailSyncUnavailableException) exception).getReason())
                .isEqualTo(GmailSyncUnavailableReason.NOT_CONNECTED);
        assertThat(syncService.currentUserStatus()).isEmpty();
        assertThat(gmail.listCalls.get()).isZero();
        verify(googleOAuthClient, never()).refreshAccessToken(anyString());
    }

    @Test
    void disconnectDeletesTheSyncedMetadataAndTheSyncState() {
        gmail.addExisting("m1", daysAgo(1));
        syncService.syncCurrentUser();
        assertThat(countRows()).isEqualTo(1);

        connectionService.disconnectCurrentUser();

        assertThat(countRows()).isZero();
        assertThat(states.find(account.getId())).isEmpty();
        assertThat(lastAuditDetails("GMAIL_DISCONNECT")).contains("\"emailRecordsDeleted\": 1");
    }

    @Test
    void disconnectFromReauthRequiredDeletesTheRecordsWithoutCallingGoogle() {
        // Day 17 phase 3, decision 1 = B: a REAUTH_REQUIRED connection can be disconnected
        // without authorizing again. There are no credentials, so Google is not called.
        insertRecord(account.getId(), SUB, "kept-1", daysAgo(1));
        gmail.rejectToken(ACCESS_TOKEN);
        when(googleOAuthClient.refreshAccessToken(REFRESH_TOKEN))
                .thenThrow(new GoogleOAuthException(GoogleOAuthErrorCode.INVALID_GRANT, "Google token refresh failed"));
        syncService.syncCurrentUser();
        assertThat(accounts.findById(account.getId()).orElseThrow().getStatus())
                .isEqualTo(ConnectedAccountStatus.REAUTH_REQUIRED);
        assertThat(countRows()).isEqualTo(1);

        GmailDisconnectResult result = connectionService.disconnectCurrentUser();

        assertThat(result).isEqualTo(GmailDisconnectResult.CREDENTIALS_ABSENT);
        ConnectedAccount reloaded = accounts.findById(account.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ConnectedAccountStatus.REVOKED);
        assertThat(reloaded.getRevokedAt()).isNotNull();
        assertThat(countRows()).isZero();
        assertThat(states.find(account.getId())).isEmpty();
        verify(googleOAuthClient, never()).revokeToken(anyString());
        assertThat(lastAuditDetails("GMAIL_DISCONNECT"))
                .contains("\"result\": \"CREDENTIALS_ABSENT\"", "\"emailRecordsDeleted\": 1");
    }

    @Test
    void connectionAfterRevokedStartsEmptyEvenIfLeftoversRemain() {
        jdbc.update("""
                UPDATE connected_accounts SET status = 'REVOKED', revoked_at = now(),
                    access_token_encrypted = NULL, refresh_token_encrypted = NULL, token_expires_at = NULL
                WHERE id = ?
                """, account.getId());
        insertRecord(account.getId(), SUB, "leftover", daysAgo(1));

        connectedAccountService.connectCurrentUser(new GoogleAccountConnection(
                SUB, "person@example.test", ACCESS_TOKEN, REFRESH_TOKEN,
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1), SCOPES));

        assertThat(countRows()).isZero();
    }

    @Test
    void auditAndLogsCarryCountsOnlyNeverMessageData(CapturedOutput output) {
        gmail.addExisting("m1", daysAgo(1));

        syncService.syncCurrentUser();

        String details = lastAuditDetails();
        assertThat(details).contains("\"result\": \"SUCCEEDED\"", "\"mode\": \"FULL\"", "\"inserted\": 1");
        assertThat(details).doesNotContain("m1", "Synthetic", "example.test", "thread-");
        assertThat(output.getAll()).contains("Gmail sync finished: result=SUCCEEDED");
        assertThat(output.getAll()).doesNotContain(
                "Synthetic subject", "Synthetic Sender", "sender-m1@example.test", ACCESS_TOKEN, REFRESH_TOKEN);
    }

    @Test
    void connectedAccountDeletionCascadesToTheNewTables() {
        insertRecord(account.getId(), SUB, "m1", daysAgo(1));
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        states.claim(account.getId(), SUB, now, now.minusMinutes(10));

        jdbc.update("DELETE FROM connected_accounts WHERE id = ?", account.getId());

        assertThat(countRows()).isZero();
        assertThat(states.find(account.getId())).isEmpty();
    }

    private ConnectedAccount connect(String sub, OffsetDateTime expiresAt) {
        String associatedData = ConnectedAccountService.associatedData(user.getId(), sub);
        return accounts.saveAndFlush(new ConnectedAccount(
                user.getId(),
                ConnectedAccountProvider.GOOGLE,
                sub,
                "person@example.test",
                encryption.encrypt(ACCESS_TOKEN, associatedData),
                encryption.encrypt(REFRESH_TOKEN, associatedData),
                expiresAt,
                SCOPES,
                encryption.keyVersion()));
    }

    private ConnectedAccount updateExpiry(OffsetDateTime expiresAt) {
        jdbc.update("UPDATE connected_accounts SET token_expires_at = ? WHERE id = ?", expiresAt, account.getId());
        return accounts.findById(account.getId()).orElseThrow();
    }

    private String decrypt(String ciphertext) {
        return encryption.decrypt(ciphertext, 1, ConnectedAccountService.associatedData(user.getId(), SUB));
    }

    private void insertRecord(UUID connectionId, String sub, String messageId, Instant internalDate) {
        records.insertIfAbsent(new NewEmailRecord(connectionId, sub, messageId, "thread-" + messageId,
                internalDate, null, null, null, List.of(), OffsetDateTime.now(ZoneOffset.UTC)));
    }

    private List<String> storedIds() {
        return jdbc.queryForList("""
                SELECT gmail_message_id FROM email_records WHERE connected_account_id = ?
                ORDER BY internal_date DESC
                """, String.class, account.getId());
    }

    private int countRows() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM email_records WHERE connected_account_id = ?", Integer.class, account.getId());
        return count == null ? 0 : count;
    }

    private String lastAuditDetails() {
        return lastAuditDetails("GMAIL_SYNC");
    }

    private String lastAuditDetails(String eventType) {
        return jdbc.queryForObject("""
                SELECT details::text FROM audit_events WHERE user_id = ? AND event_type = ?
                ORDER BY created_at DESC LIMIT 1
                """, String.class, user.getId(), eventType);
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS).minus(1, ChronoUnit.HOURS);
    }

    @TestConfiguration
    static class GmailTestConfiguration {

        @Bean
        @Primary
        GmailApiClient fakeGmailApiClient() {
            return new FakeGmailApiClient();
        }

        @Bean
        @Primary
        GoogleOAuthClient testGoogleOAuthClient() {
            return mock(GoogleOAuthClient.class);
        }
    }
}
