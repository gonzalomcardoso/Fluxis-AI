package com.fluxisai.gmail;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Gmail API client backed by Spring's {@link RestClient}.
 *
 * <p>Exceptions carry only the operation, the HTTP status and a stable code. Response
 * bodies, message ids, headers and tokens are never put in a message or a log.</p>
 */
public class RestClientGmailApiClient implements GmailApiClient {

    static final String BASE_URL = "https://gmail.googleapis.com/gmail/v1/users/me";

    private static final String PROFILE_OPERATION = "Gmail profile request";
    private static final String LIST_OPERATION = "Gmail message list";
    private static final String GET_OPERATION = "Gmail message metadata request";
    private static final String HISTORY_OPERATION = "Gmail history list";

    private final RestClient restClient;

    public RestClientGmailApiClient(RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public String currentHistoryId(String accessToken) {
        requireText(accessToken, "Access token is required");
        String uri = BASE_URL + "/profile";
        ProfilePayload payload = get(uri, accessToken, ProfilePayload.class, PROFILE_OPERATION);
        if (payload.historyId() == null || payload.historyId().isBlank()) {
            throw invalidResponse(PROFILE_OPERATION);
        }
        return payload.historyId();
    }

    @Override
    public GmailMessagePage listMessages(String accessToken, int pageSize, String pageToken) {
        requireText(accessToken, "Access token is required");
        if (pageSize < 1 || pageSize > GmailSyncProperties.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Page size out of range");
        }
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(BASE_URL + "/messages")
                .queryParam("maxResults", pageSize);
        if (pageToken != null && !pageToken.isBlank()) {
            builder.queryParam("pageToken", "{pageToken}");
        }
        // encode() before expanding: template values are encoded strictly (also '/', '+', '&').
        String uri = builder.encode().buildAndExpand(pageTokenVariables(pageToken)).toUriString();
        MessageListPayload payload = get(uri, accessToken, MessageListPayload.class, LIST_OPERATION);
        List<String> ids = new ArrayList<>();
        if (payload.messages() != null) {
            for (MessageRefPayload message : payload.messages()) {
                if (message == null || message.id() == null || message.id().isBlank()) {
                    throw invalidResponse(LIST_OPERATION);
                }
                ids.add(message.id());
            }
        }
        return new GmailMessagePage(ids, payload.nextPageToken());
    }

    @Override
    public GmailMessageMetadata getMessageMetadata(String accessToken, String messageId) {
        requireText(accessToken, "Access token is required");
        requireText(messageId, "Message id is required");
        String uri = UriComponentsBuilder.fromUriString(BASE_URL + "/messages/{id}")
                .queryParam("format", "metadata")
                .queryParam("metadataHeaders", "From")
                .queryParam("metadataHeaders", "Subject")
                .encode()
                .buildAndExpand(messageId)
                .toUriString();
        MessagePayload payload = get(uri, accessToken, MessagePayload.class, GET_OPERATION);
        if (payload.id() == null || payload.id().isBlank()
                || payload.threadId() == null || payload.threadId().isBlank()
                || payload.internalDate() == null || payload.internalDate().isBlank()) {
            throw invalidResponse(GET_OPERATION);
        }
        Instant internalDate;
        try {
            internalDate = Instant.ofEpochMilli(Long.parseLong(payload.internalDate()));
        } catch (RuntimeException exception) {
            throw invalidResponse(GET_OPERATION);
        }
        String from = null;
        String subject = null;
        if (payload.payload() != null && payload.payload().headers() != null) {
            for (HeaderPayload header : payload.payload().headers()) {
                if (header == null || header.name() == null) {
                    continue;
                }
                if (from == null && "From".equalsIgnoreCase(header.name())) {
                    from = header.value();
                } else if (subject == null && "Subject".equalsIgnoreCase(header.name())) {
                    subject = header.value();
                }
            }
        }
        return new GmailMessageMetadata(
                payload.id(),
                payload.threadId(),
                internalDate,
                payload.labelIds(),
                from,
                subject);
    }

    @Override
    public GmailHistoryPage listHistory(String accessToken, String startHistoryId, String pageToken) {
        requireText(accessToken, "Access token is required");
        requireText(startHistoryId, "Start history id is required");
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(BASE_URL + "/history")
                .queryParam("startHistoryId", "{startHistoryId}")
                .queryParam("historyTypes", "messageAdded")
                .queryParam("historyTypes", "messageDeleted");
        if (pageToken != null && !pageToken.isBlank()) {
            builder.queryParam("pageToken", "{pageToken}");
        }
        String uri = pageToken == null || pageToken.isBlank()
                ? builder.encode().buildAndExpand(startHistoryId).toUriString()
                : builder.encode().buildAndExpand(startHistoryId, pageToken).toUriString();
        HistoryListPayload payload = get(uri, accessToken, HistoryListPayload.class, HISTORY_OPERATION);
        if (payload.historyId() == null || payload.historyId().isBlank()) {
            throw invalidResponse(HISTORY_OPERATION);
        }
        Set<String> added = new LinkedHashSet<>();
        Set<String> deleted = new LinkedHashSet<>();
        if (payload.history() != null) {
            for (HistoryPayload history : payload.history()) {
                if (history == null) {
                    continue;
                }
                collectIds(history.messagesAdded(), added);
                collectIds(history.messagesDeleted(), deleted);
            }
        }
        // A message added and deleted inside the same window is simply gone.
        added.removeAll(deleted);
        return new GmailHistoryPage(List.copyOf(added), List.copyOf(deleted), payload.nextPageToken(), payload.historyId());
    }

    private static void collectIds(List<HistoryMessagePayload> changes, Set<String> target) {
        if (changes == null) {
            return;
        }
        for (HistoryMessagePayload change : changes) {
            if (change != null && change.message() != null
                    && change.message().id() != null && !change.message().id().isBlank()) {
                target.add(change.message().id());
            }
        }
    }

    private static Object[] pageTokenVariables(String pageToken) {
        return pageToken == null || pageToken.isBlank() ? new Object[0] : new Object[] {pageToken};
    }

    private <T> T get(String uri, String accessToken, Class<T> type, String operation) {
        try {
            return restClient.get()
                    .uri(URI.create(uri))
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .exchange((request, response) -> {
                        if (response.getStatusCode().is2xxSuccessful()) {
                            return readBody(response, type, operation);
                        }
                        throw httpFailure(operation, response);
                    });
        } catch (GmailApiException exception) {
            throw exception;
        } catch (RestClientResponseException exception) {
            throw httpFailure(operation, exception.getStatusCode().value(), null);
        } catch (RestClientException exception) {
            throw new GmailApiException(GmailApiErrorCode.NETWORK_ERROR,
                    operation + " failed (" + GmailApiErrorCode.NETWORK_ERROR.name() + ")");
        } catch (IllegalArgumentException exception) {
            throw invalidResponse(operation);
        }
    }

    private <T> T readBody(ConvertibleClientHttpResponse response, Class<T> type, String operation) {
        try {
            T payload = response.bodyTo(type);
            if (payload == null) {
                throw invalidResponse(operation);
            }
            return payload;
        } catch (GmailApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw invalidResponse(operation);
        }
    }

    private GmailApiException httpFailure(String operation, ConvertibleClientHttpResponse response) {
        int status;
        try {
            status = response.getStatusCode().value();
        } catch (IOException exception) {
            return new GmailApiException(GmailApiErrorCode.NETWORK_ERROR,
                    operation + " failed (" + GmailApiErrorCode.NETWORK_ERROR.name() + ")");
        }
        String reason = null;
        try {
            ErrorEnvelopePayload envelope = response.bodyTo(ErrorEnvelopePayload.class);
            if (envelope != null && envelope.error() != null && envelope.error().errors() != null) {
                for (ErrorItemPayload item : envelope.error().errors()) {
                    if (item != null && item.reason() != null) {
                        reason = item.reason();
                        break;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // The status alone classifies the failure; the body is never logged.
        }
        return httpFailure(operation, status, reason);
    }

    private GmailApiException httpFailure(String operation, int status, String reason) {
        GmailApiErrorCode code = classify(status, reason);
        return new GmailApiException(code, operation + " failed (HTTP " + status + ", " + code.name() + ")");
    }

    static GmailApiErrorCode classify(int status, String reason) {
        if (status == 401) {
            return GmailApiErrorCode.UNAUTHORIZED;
        }
        if (status == 404) {
            return GmailApiErrorCode.NOT_FOUND;
        }
        if (status == 429) {
            return GmailApiErrorCode.RATE_LIMITED;
        }
        if (status == 403) {
            return "rateLimitExceeded".equals(reason) || "userRateLimitExceeded".equals(reason)
                    ? GmailApiErrorCode.RATE_LIMITED
                    : GmailApiErrorCode.FORBIDDEN;
        }
        if (status == 400 && "failedPrecondition".equals(reason)) {
            return GmailApiErrorCode.FAILED_PRECONDITION;
        }
        if (status >= 500 && status <= 599) {
            return GmailApiErrorCode.UPSTREAM_ERROR;
        }
        return GmailApiErrorCode.BAD_REQUEST;
    }

    private static GmailApiException invalidResponse(String operation) {
        return new GmailApiException(GmailApiErrorCode.INVALID_RESPONSE,
                operation + " failed (" + GmailApiErrorCode.INVALID_RESPONSE.name() + ")");
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProfilePayload(@JsonProperty("historyId") String historyId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MessageListPayload(
            @JsonProperty("messages") List<MessageRefPayload> messages,
            @JsonProperty("nextPageToken") String nextPageToken) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MessageRefPayload(@JsonProperty("id") String id) {
    }

    // The snippet that Gmail returns with format=metadata is deliberately not mapped.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MessagePayload(
            @JsonProperty("id") String id,
            @JsonProperty("threadId") String threadId,
            @JsonProperty("labelIds") List<String> labelIds,
            @JsonProperty("internalDate") String internalDate,
            @JsonProperty("payload") MessagePartPayload payload) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MessagePartPayload(@JsonProperty("headers") List<HeaderPayload> headers) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HeaderPayload(@JsonProperty("name") String name, @JsonProperty("value") String value) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HistoryListPayload(
            @JsonProperty("history") List<HistoryPayload> history,
            @JsonProperty("nextPageToken") String nextPageToken,
            @JsonProperty("historyId") String historyId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HistoryPayload(
            @JsonProperty("messagesAdded") List<HistoryMessagePayload> messagesAdded,
            @JsonProperty("messagesDeleted") List<HistoryMessagePayload> messagesDeleted) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HistoryMessagePayload(@JsonProperty("message") MessageRefPayload message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorEnvelopePayload(@JsonProperty("error") ErrorBodyPayload error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorBodyPayload(@JsonProperty("errors") List<ErrorItemPayload> errors) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorItemPayload(@JsonProperty("reason") String reason) {
    }
}
