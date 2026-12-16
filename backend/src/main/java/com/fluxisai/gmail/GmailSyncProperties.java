package com.fluxisai.gmail;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Limits of the Gmail metadata sync (PO decisions D3, D5 and D6, 2026-12-14).
 *
 * <p>Defaults are the approved values. {@code application-dev.yml} and
 * {@code application-test.yml} let the retention window and the page size be changed
 * through environment variables, so expiry and paging can be tested by hand.</p>
 */
@ConfigurationProperties(prefix = "app.gmail.sync")
public record GmailSyncProperties(
        Integer maxMessagesPerRun,
        Integer pageSize,
        Integer retentionDays,
        Duration runLease,
        Duration tokenRefreshMargin) {

    /** Hard cap of D5: a run never processes more messages than this. */
    public static final int HARD_MAX_MESSAGES_PER_RUN = 500;
    /** Largest {@code maxResults} that Gmail accepts. */
    public static final int MAX_PAGE_SIZE = 500;

    public GmailSyncProperties {
        maxMessagesPerRun = maxMessagesPerRun == null ? 200 : maxMessagesPerRun;
        pageSize = pageSize == null ? 100 : pageSize;
        retentionDays = retentionDays == null ? 90 : retentionDays;
        runLease = runLease == null ? Duration.ofMinutes(10) : runLease;
        tokenRefreshMargin = tokenRefreshMargin == null ? Duration.ofSeconds(60) : tokenRefreshMargin;
        if (maxMessagesPerRun < 1 || maxMessagesPerRun > HARD_MAX_MESSAGES_PER_RUN) {
            throw new IllegalArgumentException(
                    "app.gmail.sync.max-messages-per-run must be between 1 and " + HARD_MAX_MESSAGES_PER_RUN);
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("app.gmail.sync.page-size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (retentionDays < 1) {
            throw new IllegalArgumentException("app.gmail.sync.retention-days must be at least 1");
        }
        if (runLease.isNegative() || runLease.isZero()) {
            throw new IllegalArgumentException("app.gmail.sync.run-lease must be positive");
        }
        if (tokenRefreshMargin.isNegative()) {
            throw new IllegalArgumentException("app.gmail.sync.token-refresh-margin must not be negative");
        }
    }

    public Duration retention() {
        return Duration.ofDays(retentionDays);
    }
}
