package com.fluxisai.gmail;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.fluxisai.audit.AuditEventService;
import com.fluxisai.common.security.CurrentUser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Gmail metadata sync, run synchronously by the user (Day 17, phase 2).
 *
 * <p>PO decisions (2026-12-14): unique key per connection, identity and message (D1);
 * metadata plus From and Subject (D4); at most {@code max-messages-per-run} messages per
 * run (D5); only messages inside the retention window (D3); state in
 * {@code gmail_sync_states} (D7); one {@code GMAIL_SYNC / SYNC} audit event per run with
 * counts only (E1).</p>
 *
 * <p>No message id, sender, subject or token is ever logged or audited.</p>
 */
@Service
public class GmailSyncService {

    private static final Logger LOGGER = LoggerFactory.getLogger(GmailSyncService.class);

    private final ConnectedAccountRepository accounts;
    private final GmailAccessTokenService tokens;
    private final GmailApiClient gmail;
    private final EmailRecordStore records;
    private final GmailSyncStateStore states;
    private final AuditEventService audit;
    private final CurrentUser currentUser;
    private final GmailSyncProperties properties;
    private final Clock clock;

    public GmailSyncService(
            ConnectedAccountRepository accounts,
            GmailAccessTokenService tokens,
            GmailApiClient gmail,
            EmailRecordStore records,
            GmailSyncStateStore states,
            AuditEventService audit,
            CurrentUser currentUser,
            GmailSyncProperties properties,
            @Qualifier("gmailOAuthClock") Clock clock) {
        this.accounts = accounts;
        this.tokens = tokens;
        this.gmail = gmail;
        this.records = records;
        this.states = states;
        this.audit = audit;
        this.currentUser = currentUser;
        this.properties = properties;
        this.clock = clock;
    }

    public GmailSyncResult syncCurrentUser() {
        ConnectedAccount account = accounts
                .findByUserIdAndProvider(currentUser.id(), ConnectedAccountProvider.GOOGLE)
                .orElseThrow(() -> new GmailSyncUnavailableException(GmailSyncUnavailableReason.NOT_CONNECTED));
        if (account.getStatus() == ConnectedAccountStatus.REVOKED) {
            throw new GmailSyncUnavailableException(GmailSyncUnavailableReason.NOT_CONNECTED);
        }
        if (account.getStatus() == ConnectedAccountStatus.REAUTH_REQUIRED) {
            throw new GmailSyncUnavailableException(GmailSyncUnavailableReason.REAUTH_REQUIRED);
        }

        OffsetDateTime startedAt = now();
        GmailSyncStateStore.ClaimedRun claim = states
                .claim(account.getId(), account.getProviderAccountId(), startedAt, startedAt.minus(properties.runLease()))
                .orElseThrow(() -> new GmailSyncUnavailableException(GmailSyncUnavailableReason.SYNC_IN_PROGRESS));

        Run run = new Run(account.getId(), account.getProviderAccountId(), account.getTokenExpiresAt(), claim);
        try {
            run.execute();
            return finish(run, null);
        } catch (SyncFailure failure) {
            return finish(run, failure.errorCode);
        } catch (RuntimeException unexpected) {
            finish(run, "INTERNAL_ERROR");
            throw unexpected;
        }
    }

    /**
     * Last sync of the current user's connection. Empty without a connection or after
     * {@code REVOKED}; in {@code REAUTH_REQUIRED} the stored records are kept and counted.
     */
    public Optional<GmailSyncStatusResponse> currentUserStatus() {
        return accounts
                .findByUserIdAndProvider(currentUser.id(), ConnectedAccountProvider.GOOGLE)
                .filter(account -> account.getStatus() != ConnectedAccountStatus.REVOKED)
                .map(account -> {
                    long stored = records.count(account.getId(), account.getProviderAccountId());
                    return states.find(account.getId())
                            // The state of a previous identity is never shown.
                            .filter(state -> state.providerAccountId().equals(account.getProviderAccountId()))
                            .map(state -> new GmailSyncStatusResponse(
                                    state.status(),
                                    state.lastMode(),
                                    state.lastSuccessAt(),
                                    state.finishedAt(),
                                    state.lastProcessed(),
                                    state.lastInserted(),
                                    state.lastDuplicates(),
                                    state.lastLimitReached(),
                                    state.lastErrorCode(),
                                    stored,
                                    properties.maxMessagesPerRun(),
                                    properties.retentionDays()))
                            .orElseGet(() -> new GmailSyncStatusResponse(
                                    null, null, null, null, 0, 0, 0, false, null, stored,
                                    properties.maxMessagesPerRun(), properties.retentionDays()));
                });
    }

    private GmailSyncResult finish(Run run, String errorCode) {
        boolean succeeded = errorCode == null;
        OffsetDateTime finishedAt = now();
        states.finish(run.claim, new GmailSyncStateStore.FinishedRun(
                succeeded,
                run.mode,
                finishedAt,
                succeeded ? run.newHistoryId : null,
                run.processed,
                run.inserted,
                run.duplicates,
                run.deleted + run.expired,
                run.errors,
                run.limitReached,
                errorCode));
        long stored = records.count(run.connectedAccountId, run.providerAccountId);
        GmailSyncResult result = new GmailSyncResult(
                succeeded ? "SUCCEEDED" : "FAILED",
                run.mode,
                run.processed,
                run.inserted,
                run.duplicates,
                run.deleted,
                run.expired,
                run.skipped,
                run.errors,
                run.limitReached,
                errorCode,
                stored,
                finishedAt);
        audit.record("GMAIL_SYNC", "GMAIL", run.connectedAccountId, "SYNC", auditDetails(result, run.historyReset));
        LOGGER.info(
                "Gmail sync finished: result={} mode={} processed={} inserted={} duplicates={} deleted={} expired={} "
                        + "skipped={} errors={} limitReached={} errorCode={} userId={}",
                result.status(), result.mode(), result.processed(), result.inserted(), result.duplicates(),
                result.deleted(), result.expired(), result.skipped(), result.errors(), result.limitReached(),
                errorCode == null ? "none" : errorCode, currentUser.id());
        return result;
    }

    /** E1: counts and stable codes only. Never message ids, senders, subjects or content. */
    private static Map<String, Object> auditDetails(GmailSyncResult result, boolean historyReset) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("result", result.status());
        details.put("mode", result.mode().name());
        details.put("processed", result.processed());
        details.put("inserted", result.inserted());
        details.put("duplicates", result.duplicates());
        details.put("deleted", result.deleted());
        details.put("expired", result.expired());
        details.put("skipped", result.skipped());
        details.put("errors", result.errors());
        details.put("limitReached", result.limitReached());
        details.put("historyReset", historyReset);
        if (result.errorCode() != null) {
            details.put("errorCode", result.errorCode());
        }
        return details;
    }

    private OffsetDateTime now() {
        // Microseconds: the precision PostgreSQL keeps, so the value read back is identical.
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** Ends the run with a stable error code; records already stored are kept. */
    private static final class SyncFailure extends RuntimeException {
        private final String errorCode;

        SyncFailure(String errorCode) {
            super(errorCode, null, false, false);
            this.errorCode = errorCode;
        }
    }

    static String errorCodeFor(GmailApiErrorCode code) {
        return switch (code) {
            case RATE_LIMITED -> "GMAIL_RATE_LIMITED";
            case UPSTREAM_ERROR, NETWORK_ERROR -> "GMAIL_UNAVAILABLE";
            case FORBIDDEN -> "GMAIL_FORBIDDEN";
            case FAILED_PRECONDITION -> "GMAIL_NOT_AVAILABLE_FOR_ACCOUNT";
            case UNAUTHORIZED -> "GMAIL_UNAUTHORIZED";
            case NOT_FOUND, BAD_REQUEST, INVALID_RESPONSE -> "GMAIL_REQUEST_FAILED";
        };
    }

    /** State of one run. */
    private final class Run {
        private final UUID connectedAccountId;
        private final String providerAccountId;
        private final OffsetDateTime tokenExpiresAt;
        private final GmailSyncStateStore.ClaimedRun claim;

        private GmailSyncMode mode;
        private String accessToken;
        private boolean refreshedAfterUnauthorized;
        private String newHistoryId;
        private boolean historyReset;
        private OffsetDateTime cutoff;
        private int processed;
        private int inserted;
        private int duplicates;
        private int deleted;
        private int expired;
        private int skipped;
        private int errors;
        private boolean limitReached;

        Run(UUID connectedAccountId, String providerAccountId, OffsetDateTime tokenExpiresAt,
                GmailSyncStateStore.ClaimedRun claim) {
            this.connectedAccountId = connectedAccountId;
            this.providerAccountId = providerAccountId;
            this.tokenExpiresAt = tokenExpiresAt;
            this.claim = claim;
            this.mode = claim.historyId() == null ? GmailSyncMode.FULL : GmailSyncMode.INCREMENTAL;
        }

        void execute() {
            // D2: leftovers of a previous identity are never kept; D3: expiry before importing.
            deleted += records.deleteOtherIdentities(connectedAccountId, providerAccountId);
            cutoff = now().minus(properties.retention());
            expired += records.deleteExpired(connectedAccountId, cutoff);

            accessToken = tokens.currentAccessToken(connectedAccountId)
                    .orElseThrow(() -> new SyncFailure("NOT_CONNECTED"));
            if (tokenExpiresAt != null && tokenExpiresAt.isBefore(now().plus(properties.tokenRefreshMargin()))) {
                refresh();
            }

            if (mode == GmailSyncMode.INCREMENTAL) {
                try {
                    incremental(claim.historyId());
                    return;
                } catch (GmailApiException exception) {
                    if (exception.getErrorCode() != GmailApiErrorCode.NOT_FOUND) {
                        throw new SyncFailure(errorCodeFor(exception.getErrorCode()));
                    }
                    // History expired at Google: start again with a new limited full sync.
                    mode = GmailSyncMode.FULL;
                    historyReset = true;
                }
            }
            try {
                full();
            } catch (GmailApiException exception) {
                throw new SyncFailure(errorCodeFor(exception.getErrorCode()));
            }
        }

        /** Newest messages until the cap or the retention window is reached (D3, D5). */
        private void full() {
            // Taken first, so changes made during this run are picked up by the next one.
            String historyId = call(token -> gmail.currentHistoryId(token));
            int cap = properties.maxMessagesPerRun();
            String pageToken = null;
            while (processed < cap) {
                int pageSize = Math.min(properties.pageSize(), cap - processed);
                String currentPageToken = pageToken;
                GmailMessagePage page = call(token -> gmail.listMessages(token, pageSize, currentPageToken));
                PageOutcome outcome = importMessages(page.messageIds());
                processed += page.messageIds().size();
                if (outcome.windowReached() || !page.hasNextPage()) {
                    break;
                }
                pageToken = page.nextPageToken();
                if (processed >= cap) {
                    limitReached = true;
                }
            }
            newHistoryId = historyId;
        }

        /** Changes since the stored history id; deletions in Gmail are applied locally. */
        private void incremental(String startHistoryId) {
            Set<String> added = new LinkedHashSet<>();
            Set<String> removed = new LinkedHashSet<>();
            String latestHistoryId = startHistoryId;
            String pageToken = null;
            do {
                String currentPageToken = pageToken;
                GmailHistoryPage page = call(token -> gmail.listHistory(token, startHistoryId, currentPageToken));
                added.addAll(page.addedMessageIds());
                removed.addAll(page.deletedMessageIds());
                latestHistoryId = page.historyId();
                pageToken = page.hasNextPage() ? page.nextPageToken() : null;
            } while (pageToken != null);
            added.removeAll(removed);

            deleted += records.deleteMessages(connectedAccountId, providerAccountId, removed);

            List<String> toImport = new ArrayList<>(added);
            int cap = properties.maxMessagesPerRun();
            if (toImport.size() > cap) {
                // The rest stays for the next run: the history id is not advanced.
                limitReached = true;
                toImport = toImport.subList(0, cap);
            }
            for (int start = 0; start < toImport.size(); start += properties.pageSize()) {
                List<String> batch = toImport.subList(start, Math.min(toImport.size(), start + properties.pageSize()));
                importMessages(batch);
                processed += batch.size();
            }
            newHistoryId = limitReached ? null : latestHistoryId;
        }

        /**
         * Stores the messages of one batch that are not stored yet and are inside the window.
         * The window is reached when every message read in the batch is older than it.
         */
        private PageOutcome importMessages(List<String> messageIds) {
            Set<String> existing = records.existingMessageIds(connectedAccountId, providerAccountId, messageIds);
            int read = 0;
            int insideWindow = 0;
            for (String messageId : messageIds) {
                if (existing.contains(messageId)) {
                    duplicates++;
                    insideWindow++;
                    continue;
                }
                GmailMessageMetadata metadata;
                try {
                    metadata = call(token -> gmail.getMessageMetadata(token, messageId));
                } catch (GmailApiException exception) {
                    if (exception.getErrorCode() == GmailApiErrorCode.NOT_FOUND) {
                        skipped++;
                        continue;
                    }
                    if (exception.getErrorCode() == GmailApiErrorCode.INVALID_RESPONSE) {
                        errors++;
                        continue;
                    }
                    throw exception;
                }
                read++;
                if (metadata.internalDate().isBefore(cutoff.toInstant())) {
                    skipped++;
                    continue;
                }
                insideWindow++;
                if (records.insertIfAbsent(toRecord(metadata))) {
                    inserted++;
                } else {
                    duplicates++;
                }
            }
            return new PageOutcome(read > 0 && insideWindow == 0);
        }

        private NewEmailRecord toRecord(GmailMessageMetadata metadata) {
            GmailHeaderValues.Sender sender = GmailHeaderValues.parseFrom(metadata.fromHeader());
            Instant internalDate = metadata.internalDate();
            return new NewEmailRecord(
                    connectedAccountId,
                    providerAccountId,
                    metadata.id(),
                    metadata.threadId(),
                    internalDate,
                    sender.address(),
                    sender.name(),
                    GmailHeaderValues.subject(metadata.subject()),
                    metadata.labelIds(),
                    now());
        }

        /** Runs a Gmail call; on the first {@code 401} of the run, refreshes and retries once. */
        private <T> T call(Function<String, T> request) {
            try {
                return request.apply(accessToken);
            } catch (GmailApiException exception) {
                if (exception.getErrorCode() != GmailApiErrorCode.UNAUTHORIZED || refreshedAfterUnauthorized) {
                    throw exception;
                }
                refreshedAfterUnauthorized = true;
                refresh();
                return request.apply(accessToken);
            }
        }

        private void refresh() {
            GmailAccessTokenService.TokenRefreshOutcome outcome = tokens.refresh(connectedAccountId, accessToken);
            if (outcome.kind() != GmailAccessTokenService.TokenRefreshOutcome.Kind.REFRESHED) {
                throw new SyncFailure(outcome.errorCode());
            }
            accessToken = outcome.accessToken();
        }
    }

    private record PageOutcome(boolean windowReached) {
    }
}
