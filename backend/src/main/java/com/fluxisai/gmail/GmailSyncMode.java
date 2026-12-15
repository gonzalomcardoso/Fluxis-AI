package com.fluxisai.gmail;

/** How a run found the messages to import. */
public enum GmailSyncMode {
    /** Newest messages up to the cap and the retention window (first run, or history expired). */
    FULL,
    /** Changes since the stored {@code historyId}. */
    INCREMENTAL
}
