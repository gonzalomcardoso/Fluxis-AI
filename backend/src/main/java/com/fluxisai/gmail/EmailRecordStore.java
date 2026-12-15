package com.fluxisai.gmail;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistence of synced Gmail metadata ({@code email_records}, V18).
 *
 * <p>Every read and delete is scoped to one connection, and reads also to its current
 * Google identity (PO decision D1). The unique constraint, not this code, is the final
 * guard against duplicates.</p>
 */
@Repository
public class EmailRecordStore {

    private final JdbcTemplate jdbc;

    public EmailRecordStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts one record; returns {@code false} if the same message is already stored. */
    public boolean insertIfAbsent(NewEmailRecord record) {
        int inserted = jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO email_records (
                        id, connected_account_id, provider_account_id, gmail_message_id, gmail_thread_id,
                        internal_date, from_address, from_name, subject, gmail_label_ids, synced_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT ON CONSTRAINT ux_email_records_account_identity_message DO NOTHING
                    """);
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, record.connectedAccountId());
            statement.setString(3, record.providerAccountId());
            statement.setString(4, record.gmailMessageId());
            statement.setString(5, record.gmailThreadId());
            statement.setObject(6, OffsetDateTime.ofInstant(record.internalDate(), ZoneOffset.UTC));
            statement.setString(7, record.fromAddress());
            statement.setString(8, record.fromName());
            statement.setString(9, record.subject());
            statement.setArray(10, connection.createArrayOf("text", record.labelIds().toArray()));
            statement.setObject(11, record.syncedAt());
            return statement;
        });
        return inserted == 1;
    }

    /** The ids of {@code messageIds} already stored for this connection and identity. */
    public Set<String> existingMessageIds(UUID connectedAccountId, String providerAccountId, Collection<String> messageIds) {
        if (messageIds.isEmpty()) {
            return Set.of();
        }
        List<String> found = jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    SELECT gmail_message_id FROM email_records
                    WHERE connected_account_id = ? AND provider_account_id = ? AND gmail_message_id = ANY (?)
                    """);
            statement.setObject(1, connectedAccountId);
            statement.setString(2, providerAccountId);
            statement.setArray(3, textArray(connection, messageIds));
            return statement;
        }, (row, index) -> row.getString(1));
        return new HashSet<>(found);
    }

    /** Deletes the given messages (deleted in Gmail); returns how many were stored. */
    public int deleteMessages(UUID connectedAccountId, String providerAccountId, Collection<String> messageIds) {
        if (messageIds.isEmpty()) {
            return 0;
        }
        return jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM email_records
                    WHERE connected_account_id = ? AND provider_account_id = ? AND gmail_message_id = ANY (?)
                    """);
            statement.setObject(1, connectedAccountId);
            statement.setString(2, providerAccountId);
            statement.setArray(3, textArray(connection, messageIds));
            return statement;
        });
    }

    /** D2-A: everything synced for a connection, whatever the identity. */
    public int deleteByConnection(UUID connectedAccountId) {
        return jdbc.update("DELETE FROM email_records WHERE connected_account_id = ?", connectedAccountId);
    }

    /** Leftovers of a previous Google identity of the same connection. */
    public int deleteOtherIdentities(UUID connectedAccountId, String providerAccountId) {
        return jdbc.update(
                "DELETE FROM email_records WHERE connected_account_id = ? AND provider_account_id <> ?",
                connectedAccountId,
                providerAccountId);
    }

    /** D3: records of one connection older than the retention cut-off. */
    public int deleteExpired(UUID connectedAccountId, OffsetDateTime cutoff) {
        return jdbc.update(
                "DELETE FROM email_records WHERE connected_account_id = ? AND internal_date < ?",
                connectedAccountId,
                cutoff);
    }

    /** D6: records of every connection older than the retention cut-off. */
    public int deleteAllExpired(OffsetDateTime cutoff) {
        return jdbc.update("DELETE FROM email_records WHERE internal_date < ?", cutoff);
    }

    public long count(UUID connectedAccountId, String providerAccountId) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM email_records WHERE connected_account_id = ? AND provider_account_id = ?",
                Long.class,
                connectedAccountId,
                providerAccountId);
        return count == null ? 0 : count;
    }

    private static Array textArray(Connection connection, Collection<String> values) throws SQLException {
        return connection.createArrayOf("text", values.toArray());
    }
}
