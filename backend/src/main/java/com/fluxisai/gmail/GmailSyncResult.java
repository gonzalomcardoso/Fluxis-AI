package com.fluxisai.gmail;

import java.time.OffsetDateTime;

/**
 * Outcome of one sync run, as returned by {@code POST /api/gmail/sync}. Counts only: no
 * message ids, senders or subjects.
 *
 * @param processed   message ids examined in this run (bounded by the cap)
 * @param inserted    new records stored
 * @param duplicates  messages that were already stored
 * @param deleted     records removed because the message was deleted in Gmail
 * @param expired     records removed by the retention window
 * @param skipped     messages not stored: older than the window, or gone before they were read
 * @param errors      messages that could not be read and were skipped
 * @param limitReached the cap stopped the run with more messages left in Gmail
 * @param errorCode   stable code when {@code status} is {@code FAILED}
 * @param storedMessages records stored for this connection after the run
 */
public record GmailSyncResult(
        String status,
        GmailSyncMode mode,
        int processed,
        int inserted,
        int duplicates,
        int deleted,
        int expired,
        int skipped,
        int errors,
        boolean limitReached,
        String errorCode,
        long storedMessages,
        OffsetDateTime finishedAt) {
}
