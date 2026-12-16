package com.fluxisai.gmail;

import java.util.List;

/** One page of {@code users.history.list}, reduced to added and deleted message ids. */
public record GmailHistoryPage(
        List<String> addedMessageIds,
        List<String> deletedMessageIds,
        String nextPageToken,
        String historyId) {

    public GmailHistoryPage {
        addedMessageIds = addedMessageIds == null ? List.of() : List.copyOf(addedMessageIds);
        deletedMessageIds = deletedMessageIds == null ? List.of() : List.copyOf(deletedMessageIds);
    }

    public boolean hasNextPage() {
        return nextPageToken != null && !nextPageToken.isBlank();
    }
}
