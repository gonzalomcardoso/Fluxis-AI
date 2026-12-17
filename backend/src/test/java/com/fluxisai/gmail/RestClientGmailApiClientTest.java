package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class RestClientGmailApiClientTest {

    private static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final String TOKEN = "SENTINEL-ACCESS";

    private MockRestServiceServer server;
    private RestClientGmailApiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RestClientGmailApiClient(builder.build());
    }

    @AfterEach
    void verifyServer() {
        server.verify();
    }

    @Test
    void readsTheCurrentHistoryIdAndIgnoresTheMailboxAddress() {
        server.expect(requestTo(BASE + "/profile"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess("""
                        {"emailAddress":"person@example.test","messagesTotal":3,"historyId":"4321"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.currentHistoryId(TOKEN)).isEqualTo("4321");
    }

    @Test
    void listsMessageIdsWithPageSizeAndPageToken() {
        server.expect(requestTo(BASE + "/messages?maxResults=2&pageToken=next%2Fpage%2Bx%26y"))
                .andRespond(withSuccess("""
                        {"messages":[{"id":"a1","threadId":"t1"},{"id":"a2","threadId":"t2"}],
                         "nextPageToken":"token-3","resultSizeEstimate":10}
                        """, MediaType.APPLICATION_JSON));

        GmailMessagePage page = client.listMessages(TOKEN, 2, "next/page+x&y");

        assertThat(page.messageIds()).containsExactly("a1", "a2");
        assertThat(page.nextPageToken()).isEqualTo("token-3");
    }

    @Test
    void emptyMailboxHasNoMessagesAndNoNextPage() {
        server.expect(requestTo(BASE + "/messages?maxResults=100"))
                .andRespond(withSuccess("{\"resultSizeEstimate\":0}", MediaType.APPLICATION_JSON));

        GmailMessagePage page = client.listMessages(TOKEN, 100, null);

        assertThat(page.messageIds()).isEmpty();
        assertThat(page.hasNextPage()).isFalse();
    }

    @Test
    void readsOnlyMetadataHeadersFromAndSubject() {
        server.expect(requestTo(BASE + "/messages/a1?format=metadata&metadataHeaders=From&metadataHeaders=Subject"))
                .andRespond(withSuccess("""
                        {"id":"a1","threadId":"t1","labelIds":["INBOX","UNREAD"],
                         "snippet":"SENTINEL-SNIPPET","historyId":"99","internalDate":"1765000000000",
                         "payload":{"headers":[
                           {"name":"Subject","value":"Synthetic subject"},
                           {"name":"From","value":"Synthetic Sender <sender@example.test>"}]}}
                        """, MediaType.APPLICATION_JSON));

        GmailMessageMetadata metadata = client.getMessageMetadata(TOKEN, "a1");

        assertThat(metadata.id()).isEqualTo("a1");
        assertThat(metadata.threadId()).isEqualTo("t1");
        assertThat(metadata.internalDate()).isEqualTo(Instant.ofEpochMilli(1765000000000L));
        assertThat(metadata.labelIds()).containsExactly("INBOX", "UNREAD");
        assertThat(metadata.fromHeader()).isEqualTo("Synthetic Sender <sender@example.test>");
        assertThat(metadata.subject()).isEqualTo("Synthetic subject");
        // The snippet is never mapped, and toString never prints sender or subject.
        assertThat(metadata.toString()).doesNotContain("Synthetic", "example.test", "SENTINEL-SNIPPET");
    }

    @Test
    void historyKeepsAddedAndDeletedIdsAndDropsMessagesAddedAndDeletedInTheWindow() {
        server.expect(requestTo(BASE
                        + "/history?startHistoryId=100&historyTypes=messageAdded&historyTypes=messageDeleted"))
                .andRespond(withSuccess("""
                        {"historyId":"120","history":[
                          {"id":"101","messagesAdded":[{"message":{"id":"n1"}},{"message":{"id":"n2"}}]},
                          {"id":"102","messagesDeleted":[{"message":{"id":"n2"}},{"message":{"id":"old"}}]},
                          {"id":"103","messagesAdded":[{"message":{"id":"n1"}}]}]}
                        """, MediaType.APPLICATION_JSON));

        GmailHistoryPage page = client.listHistory(TOKEN, "100", null);

        assertThat(page.addedMessageIds()).containsExactly("n1");
        assertThat(page.deletedMessageIds()).containsExactly("n2", "old");
        assertThat(page.historyId()).isEqualTo("120");
        assertThat(page.hasNextPage()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "401, , UNAUTHORIZED",
            "404, notFound, NOT_FOUND",
            "429, , RATE_LIMITED",
            "403, userRateLimitExceeded, RATE_LIMITED",
            "403, rateLimitExceeded, RATE_LIMITED",
            "403, insufficientPermissions, FORBIDDEN",
            "400, failedPrecondition, FAILED_PRECONDITION",
            "400, invalidArgument, BAD_REQUEST",
            "500, backendError, UPSTREAM_ERROR",
            "503, , UPSTREAM_ERROR"
    })
    void classifiesFailuresWithoutCopyingTheBody(int status, String reason, GmailApiErrorCode expected) {
        String body = reason == null
                ? "{\"error\":{\"code\":" + status + ",\"message\":\"SENTINEL-BODY\"}}"
                : "{\"error\":{\"code\":" + status + ",\"message\":\"SENTINEL-BODY\",\"errors\":[{\"reason\":\""
                        + reason + "\",\"message\":\"SENTINEL-BODY\"}]}}";
        server.expect(requestTo(BASE + "/profile"))
                .andRespond(withStatus(HttpStatus.valueOf(status)).contentType(MediaType.APPLICATION_JSON).body(body));

        assertThatThrownBy(() -> client.currentHistoryId(TOKEN))
                .isInstanceOfSatisfying(GmailApiException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(expected);
                    assertThat(exception.getMessage())
                            .contains("HTTP " + status)
                            .doesNotContain("SENTINEL-BODY", TOKEN);
                });
    }

    @Test
    void networkFailureIsClassifiedWithoutDetails() {
        server.expect(requestTo(BASE + "/profile")).andRespond(withException(new SocketTimeoutException("SENTINEL-IO")));

        assertThatThrownBy(() -> client.currentHistoryId(TOKEN))
                .isInstanceOfSatisfying(GmailApiException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(GmailApiErrorCode.NETWORK_ERROR);
                    assertThat(exception.getMessage()).doesNotContain("SENTINEL-IO", TOKEN);
                });
    }

    @Test
    void messageWithoutDateIsAnInvalidResponse() {
        server.expect(requestTo(BASE + "/messages/a1?format=metadata&metadataHeaders=From&metadataHeaders=Subject"))
                .andRespond(withSuccess("{\"id\":\"a1\",\"threadId\":\"t1\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.getMessageMetadata(TOKEN, "a1"))
                .isInstanceOfSatisfying(GmailApiException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(GmailApiErrorCode.INVALID_RESPONSE));
    }
}
