package com.fluxisai.gmail;

import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * PO decision D2-A (2026-12-14): the metadata synced for a connection is deleted, without
 * recovery, when the user disconnects it. {@code REAUTH_REQUIRED} deletes nothing.
 */
@Component
public class GmailSyncDataCleaner {

    private final EmailRecordStore records;
    private final GmailSyncStateStore states;

    public GmailSyncDataCleaner(EmailRecordStore records, GmailSyncStateStore states) {
        this.records = records;
        this.states = states;
    }

    /** Deletes every record and the sync state of the connection; returns the records deleted. */
    @Transactional
    public int deleteForConnection(UUID connectedAccountId) {
        int deleted = records.deleteByConnection(connectedAccountId);
        states.delete(connectedAccountId);
        return deleted;
    }
}
