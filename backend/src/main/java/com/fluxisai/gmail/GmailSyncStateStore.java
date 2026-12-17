package com.fluxisai.gmail;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Sync state per connection ({@code gmail_sync_states}, V18, PO decision D7).
 *
 * <p>A run starts with one conditional upsert: it succeeds only when no other run holds
 * the row, or when that run's lease expired (crash). The {@code historyId} of a previous
 * Google identity is dropped in the same statement, so it is never reused.</p>
 */
@Repository
public class GmailSyncStateStore {

    private final JdbcTemplate jdbc;

    public GmailSyncStateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Marks the connection as {@code RUNNING}. Empty when another run holds a valid lease.
     *
     * @param leaseExpiredBefore a run started before this instant is considered dead
     */
    public Optional<ClaimedRun> claim(
            UUID connectedAccountId,
            String providerAccountId,
            OffsetDateTime startedAt,
            OffsetDateTime leaseExpiredBefore) {
        List<ClaimedRun> claimed = jdbc.query("""
                INSERT INTO gmail_sync_states AS s
                    (connected_account_id, provider_account_id, status, started_at, updated_at)
                VALUES (?, ?, 'RUNNING', ?, ?)
                ON CONFLICT (connected_account_id) DO UPDATE SET
                    status = 'RUNNING',
                    started_at = EXCLUDED.started_at,
                    updated_at = EXCLUDED.updated_at,
                    history_id = CASE
                        WHEN s.provider_account_id = EXCLUDED.provider_account_id THEN s.history_id
                        ELSE NULL END,
                    last_success_at = CASE
                        WHEN s.provider_account_id = EXCLUDED.provider_account_id THEN s.last_success_at
                        ELSE NULL END,
                    provider_account_id = EXCLUDED.provider_account_id
                WHERE s.status <> 'RUNNING' OR s.started_at < ?
                RETURNING history_id, started_at
                """,
                (row, index) -> new ClaimedRun(
                        connectedAccountId,
                        providerAccountId,
                        row.getString("history_id"),
                        row.getObject("started_at", OffsetDateTime.class)),
                connectedAccountId,
                providerAccountId,
                startedAt,
                startedAt,
                leaseExpiredBefore);
        return claimed.stream().findFirst();
    }

    /**
     * Ends a run. Only the run that holds the row ({@code started_at} unchanged) can end it.
     *
     * @param newHistoryId the history id to keep from now on, or {@code null} to keep the
     *                     stored one
     */
    public boolean finish(ClaimedRun run, FinishedRun result) {
        int updated = jdbc.update("""
                UPDATE gmail_sync_states SET
                    status = ?,
                    finished_at = ?,
                    last_success_at = CASE WHEN ? THEN ? ELSE last_success_at END,
                    history_id = COALESCE(?, history_id),
                    last_mode = ?,
                    last_processed = ?,
                    last_inserted = ?,
                    last_duplicates = ?,
                    last_deleted = ?,
                    last_errors = ?,
                    last_limit_reached = ?,
                    last_error_code = ?,
                    updated_at = ?
                WHERE connected_account_id = ? AND status = 'RUNNING' AND started_at = ?
                """,
                result.succeeded() ? "SUCCEEDED" : "FAILED",
                result.finishedAt(),
                result.succeeded(),
                result.finishedAt(),
                result.newHistoryId(),
                result.mode().name(),
                result.processed(),
                result.inserted(),
                result.duplicates(),
                result.deleted(),
                result.errors(),
                result.limitReached(),
                result.errorCode(),
                result.finishedAt(),
                run.connectedAccountId(),
                run.startedAt());
        return updated == 1;
    }

    public Optional<GmailSyncState> find(UUID connectedAccountId) {
        return jdbc.query("""
                SELECT connected_account_id, provider_account_id, status, history_id, started_at, finished_at,
                       last_success_at, last_mode, last_processed, last_inserted, last_duplicates,
                       last_deleted, last_errors, last_limit_reached, last_error_code
                FROM gmail_sync_states WHERE connected_account_id = ?
                """, GmailSyncStateStore::toState, connectedAccountId).stream().findFirst();
    }

    /** D2-A: the state goes with the records when the user disconnects. */
    public int delete(UUID connectedAccountId) {
        return jdbc.update("DELETE FROM gmail_sync_states WHERE connected_account_id = ?", connectedAccountId);
    }

    private static GmailSyncState toState(ResultSet row, int index) throws SQLException {
        return new GmailSyncState(
                row.getObject("connected_account_id", UUID.class),
                row.getString("provider_account_id"),
                row.getString("status"),
                row.getString("history_id"),
                row.getObject("started_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class),
                row.getObject("last_success_at", OffsetDateTime.class),
                row.getString("last_mode"),
                row.getInt("last_processed"),
                row.getInt("last_inserted"),
                row.getInt("last_duplicates"),
                row.getInt("last_deleted"),
                row.getInt("last_errors"),
                row.getBoolean("last_limit_reached"),
                row.getString("last_error_code"));
    }

    /** A run that holds the state row. */
    public record ClaimedRun(
            UUID connectedAccountId,
            String providerAccountId,
            String historyId,
            OffsetDateTime startedAt) {
    }

    /** The outcome written when a run ends. */
    public record FinishedRun(
            boolean succeeded,
            GmailSyncMode mode,
            OffsetDateTime finishedAt,
            String newHistoryId,
            int processed,
            int inserted,
            int duplicates,
            int deleted,
            int errors,
            boolean limitReached,
            String errorCode) {
    }

    /** A stored state row. */
    public record GmailSyncState(
            UUID connectedAccountId,
            String providerAccountId,
            String status,
            String historyId,
            OffsetDateTime startedAt,
            OffsetDateTime finishedAt,
            OffsetDateTime lastSuccessAt,
            String lastMode,
            int lastProcessed,
            int lastInserted,
            int lastDuplicates,
            int lastDeleted,
            int lastErrors,
            boolean lastLimitReached,
            String lastErrorCode) {
    }
}
