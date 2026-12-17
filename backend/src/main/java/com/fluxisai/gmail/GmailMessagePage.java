package com.fluxisai.gmail;

import java.util.List;

/** One page of {@code users.messages.list}: message ids only. */
public record GmailMessagePage(List<String> messageIds, String nextPageToken) {

    public GmailMessagePage {
        messageIds = messageIds == null ? List.of() : List.copyOf(messageIds);
    }

    public boolean hasNextPage() {
        return nextPageToken != null && !nextPageToken.isBlank();
    }
}
