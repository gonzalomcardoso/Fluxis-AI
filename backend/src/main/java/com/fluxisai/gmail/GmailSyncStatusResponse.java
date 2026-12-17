package com.fluxisai.gmail;

import java.time.OffsetDateTime;

/**
 * Last sync of the current connection, for the panel. {@code status} is {@code null} when
 * the current Google identity was never synced.
 */
public record GmailSyncStatusResponse(
        String status,
        String lastMode,
        OffsetDateTime lastSuccessAt,
        OffsetDateTime finishedAt,
        int lastProcessed,
        int lastInserted,
        int lastDuplicates,
        boolean lastLimitReached,
        String lastErrorCode,
        long storedMessages,
        int maxMessagesPerRun,
        int retentionDays) {
}
