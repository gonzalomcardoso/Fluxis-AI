package com.fluxisai.gmail;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * PO decision D6 (2026-12-14): daily local purge of metadata older than the retention
 * window (D3). It only deletes rows: it never calls Google and never refreshes tokens.
 */
@Component
@ConditionalOnProperty(prefix = "app.gmail.retention-purge", name = "enabled", havingValue = "true", matchIfMissing = true)
public class GmailRetentionPurgeJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(GmailRetentionPurgeJob.class);

    private final EmailRecordStore records;
    private final GmailSyncProperties properties;
    private final Clock clock;

    public GmailRetentionPurgeJob(
            EmailRecordStore records,
            GmailSyncProperties properties,
            @Qualifier("gmailOAuthClock") Clock clock) {
        this.records = records;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.gmail.retention-purge.cron:0 30 3 * * *}", zone = "UTC")
    public void purgeExpired() {
        int deleted = purge();
        LOGGER.info("Gmail retention purge finished: deleted={} retentionDays={}", deleted, properties.retentionDays());
    }

    /** Deletes every record older than the window; returns how many. */
    public int purge() {
        OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(properties.retention());
        return records.deleteAllExpired(cutoff);
    }
}
