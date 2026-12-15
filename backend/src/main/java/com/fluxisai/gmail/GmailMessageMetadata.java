package com.fluxisai.gmail;

import java.time.Instant;
import java.util.List;

/**
 * The metadata kept from one Gmail message (PO decision D4). Sender and subject are
 * personal data: {@link #toString()} leaves them out so they never reach a log.
 */
public record GmailMessageMetadata(
        String id,
        String threadId,
        Instant internalDate,
        List<String> labelIds,
        String fromHeader,
        String subject) {

    public GmailMessageMetadata {
        labelIds = labelIds == null ? List.of() : List.copyOf(labelIds);
    }

    @Override
    public String toString() {
        return "GmailMessageMetadata[internalDate=%s, labels=%d]".formatted(internalDate, labelIds.size());
    }
}
