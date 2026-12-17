package com.fluxisai.gmail;

/**
 * Client boundary for the Gmail API calls the metadata sync needs. Only calls allowed by
 * the {@code gmail.metadata} scope: no {@code q} search, no bodies.
 */
public interface GmailApiClient {

    /** Current mailbox {@code historyId} ({@code users.getProfile}). */
    String currentHistoryId(String accessToken);

    /** One page of message ids, newest first in practice but not guaranteed. */
    GmailMessagePage listMessages(String accessToken, int pageSize, String pageToken);

    /** {@code users.messages.get} with {@code format=metadata}, headers From and Subject. */
    GmailMessageMetadata getMessageMetadata(String accessToken, String messageId);

    /** One page of mailbox changes since {@code startHistoryId}. */
    GmailHistoryPage listHistory(String accessToken, String startHistoryId, String pageToken);
}
