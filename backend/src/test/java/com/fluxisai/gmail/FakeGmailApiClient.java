package com.fluxisai.gmail;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory Gmail mailbox for the sync tests. Synthetic data only: no real messages,
 * addresses or tokens.
 */
class FakeGmailApiClient implements GmailApiClient {

    private final List<GmailMessageMetadata> mailbox = new ArrayList<>();
    private final List<String> addedSinceHistory = new ArrayList<>();
    private final List<String> deletedSinceHistory = new ArrayList<>();
    private final Set<String> validTokens = new HashSet<>();
    private final Set<String> unreadableMessages = new HashSet<>();
    private String historyId = "1000";
    private boolean historyExpired;
    private GmailApiErrorCode listFailure;
    final AtomicInteger metadataCalls = new AtomicInteger();
    final AtomicInteger listCalls = new AtomicInteger();

    synchronized void reset() {
        mailbox.clear();
        addedSinceHistory.clear();
        deletedSinceHistory.clear();
        validTokens.clear();
        unreadableMessages.clear();
        historyId = "1000";
        historyExpired = false;
        listFailure = null;
        metadataCalls.set(0);
        listCalls.set(0);
    }

    synchronized void acceptToken(String token) {
        validTokens.add(token);
    }

    synchronized void rejectToken(String token) {
        validTokens.remove(token);
    }

    /** Adds a message to the mailbox, as if it was already there before any sync. */
    synchronized void addExisting(String id, Instant internalDate) {
        mailbox.add(message(id, internalDate));
        mailbox.sort(Comparator.comparing(GmailMessageMetadata::internalDate).reversed());
    }

    /** A message that arrives after the last sync: it appears in the history. */
    synchronized void receive(String id, Instant internalDate) {
        addExisting(id, internalDate);
        addedSinceHistory.add(id);
        historyId = String.valueOf(Long.parseLong(historyId) + 1);
    }

    /** A message deleted in Gmail after the last sync. */
    synchronized void delete(String id) {
        mailbox.removeIf(message -> message.id().equals(id));
        deletedSinceHistory.add(id);
        historyId = String.valueOf(Long.parseLong(historyId) + 1);
    }

    synchronized void expireHistory() {
        historyExpired = true;
    }

    synchronized void failListing(GmailApiErrorCode code) {
        listFailure = code;
    }

    synchronized void makeUnreadable(String id) {
        unreadableMessages.add(id);
    }

    synchronized void clearHistory() {
        addedSinceHistory.clear();
        deletedSinceHistory.clear();
    }

    static GmailMessageMetadata message(String id, Instant internalDate) {
        return new GmailMessageMetadata(
                id,
                "thread-" + id,
                internalDate,
                List.of("INBOX", "UNREAD"),
                "\"Synthetic Sender " + id + "\" <sender-" + id + "@example.test>",
                "Synthetic subject " + id);
    }

    @Override
    public synchronized String currentHistoryId(String accessToken) {
        authorize(accessToken);
        return historyId;
    }

    @Override
    public synchronized GmailMessagePage listMessages(String accessToken, int pageSize, String pageToken) {
        authorize(accessToken);
        listCalls.incrementAndGet();
        if (listFailure != null) {
            throw new GmailApiException(listFailure, "Gmail message list failed (" + listFailure + ")");
        }
        int offset = pageToken == null ? 0 : Integer.parseInt(pageToken);
        int end = Math.min(mailbox.size(), offset + pageSize);
        List<String> ids = mailbox.subList(offset, end).stream().map(GmailMessageMetadata::id).toList();
        return new GmailMessagePage(ids, end < mailbox.size() ? String.valueOf(end) : null);
    }

    @Override
    public synchronized GmailMessageMetadata getMessageMetadata(String accessToken, String messageId) {
        authorize(accessToken);
        metadataCalls.incrementAndGet();
        if (unreadableMessages.contains(messageId)) {
            throw new GmailApiException(GmailApiErrorCode.INVALID_RESPONSE, "Gmail message metadata request failed");
        }
        return mailbox.stream()
                .filter(message -> message.id().equals(messageId))
                .findFirst()
                .orElseThrow(() -> new GmailApiException(GmailApiErrorCode.NOT_FOUND, "Gmail message metadata request failed"));
    }

    @Override
    public synchronized GmailHistoryPage listHistory(String accessToken, String startHistoryId, String pageToken) {
        authorize(accessToken);
        if (historyExpired) {
            throw new GmailApiException(GmailApiErrorCode.NOT_FOUND, "Gmail history list failed (HTTP 404, NOT_FOUND)");
        }
        List<String> added = new ArrayList<>(addedSinceHistory);
        added.removeAll(deletedSinceHistory);
        return new GmailHistoryPage(added, List.copyOf(deletedSinceHistory), null, historyId);
    }

    private void authorize(String accessToken) {
        if (!validTokens.contains(accessToken)) {
            throw new GmailApiException(GmailApiErrorCode.UNAUTHORIZED, "Gmail request failed (HTTP 401, UNAUTHORIZED)");
        }
    }
}
