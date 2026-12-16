package com.fluxisai.gmail;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One row to insert into {@code email_records}. {@link #toString()} leaves out the sender
 * and the subject, which are personal data and never go to logs (PO decision D4).
 */
public record NewEmailRecord(
        UUID connectedAccountId,
        String providerAccountId,
        String gmailMessageId,
        String gmailThreadId,
        Instant internalDate,
        String fromAddress,
        String fromName,
        String subject,
        List<String> labelIds,
        OffsetDateTime syncedAt) {

    public NewEmailRecord {
        labelIds = labelIds == null ? List.of() : List.copyOf(labelIds);
    }

    @Override
    public String toString() {
        return "NewEmailRecord[internalDate=%s, labels=%d]".formatted(internalDate, labelIds.size());
    }
}
