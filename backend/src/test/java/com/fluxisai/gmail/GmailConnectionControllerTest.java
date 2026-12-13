package com.fluxisai.gmail;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(GmailConnectionController.class)
@AutoConfigureMockMvc
@WithMockUser
class GmailConnectionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ConnectedAccountService connectedAccounts;

    @MockitoBean
    private GmailConnectionService connectionService;

    @Test
    void statusReturnsPublicConnectionMetadataWithoutTokens() throws Exception {
        when(connectedAccounts.currentUserConnection()).thenReturn(Optional.of(response("person@example.test")));

        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountEmail").value("person@example.test"))
                .andExpect(jsonPath("$.providerAccountId").value("google-sub-123"))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(jsonPath("$.accessTokenEncrypted").doesNotExist())
                .andExpect(jsonPath("$.refreshTokenEncrypted").doesNotExist());
    }

    @Test
    void statusReturnsNoContentWhenNoAccountIsConnected() throws Exception {
        when(connectedAccounts.currentUserConnection()).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
    }

    @Test
    void statusIsScopedToTheAuthenticatedUser() throws Exception {
        when(connectedAccounts.currentUserConnection()).thenAnswer(invocation -> {
            String username = SecurityContextHolder.getContext().getAuthentication().getName();
            return "alice".equals(username)
                    ? Optional.of(response("alice@example.test"))
                    : Optional.empty();
        });

        mockMvc.perform(get("/api/gmail/connection/status").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountEmail").value("alice@example.test"));
        mockMvc.perform(get("/api/gmail/connection/status").with(user("bob")))
                .andExpect(status().isNoContent());
    }

    @Test
    void disconnectRequiresCsrfAndDelegatesWhenPresent() throws Exception {
        when(connectionService.disconnectCurrentUser())
                .thenReturn(GmailDisconnectResult.REMOTE_REVOCATION_CONFIRMED);

        mockMvc.perform(delete("/api/gmail/connection").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value("REMOTE_REVOCATION_CONFIRMED"));

        verify(connectionService).disconnectCurrentUser();
    }

    @Test
    void disconnectWithoutCsrfIsRejected() throws Exception {
        mockMvc.perform(delete("/api/gmail/connection"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(connectionService);
    }

    @Test
    void statusExposesReauthorizationWithoutCredentials() throws Exception {
        when(connectedAccounts.currentUserConnection()).thenReturn(Optional.of(
                response("person@example.test", ConnectedAccountStatus.REAUTH_REQUIRED)));

        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REAUTH_REQUIRED"))
                .andExpect(jsonPath("$.accessTokenEncrypted").doesNotExist());
    }

    @Test
    void statusOfARevokedConnectionExposesNoIdentityData() throws Exception {
        ConnectedAccount account = account();
        account.revoke();
        when(connectedAccounts.currentUserConnection())
                .thenReturn(Optional.of(ConnectedAccountResponse.from(account)));

        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.provider").value("GOOGLE"))
                .andExpect(jsonPath("$.connectedAt").exists())
                .andExpect(jsonPath("$.providerAccountId").value(nullValue()))
                .andExpect(jsonPath("$.accountEmail").value(nullValue()))
                .andExpect(jsonPath("$.grantedScopes").value(nullValue()))
                .andExpect(jsonPath("$.tokenExpiresAt").value(nullValue()))
                .andExpect(content().string(not(containsString("person@example.test"))))
                .andExpect(content().string(not(containsString("google-sub-123"))));
    }

    @Test
    void statusRequiringReauthorizationKeepsOnlyTheAccountEmail() throws Exception {
        ConnectedAccount account = account();
        account.requireReauthorization();
        when(connectedAccounts.currentUserConnection())
                .thenReturn(Optional.of(ConnectedAccountResponse.from(account)));

        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REAUTH_REQUIRED"))
                .andExpect(jsonPath("$.accountEmail").value("person@example.test"))
                .andExpect(jsonPath("$.providerAccountId").value(nullValue()))
                .andExpect(jsonPath("$.grantedScopes").value(nullValue()))
                .andExpect(jsonPath("$.tokenExpiresAt").value(nullValue()))
                .andExpect(content().string(not(containsString("google-sub-123"))));
    }

    private ConnectedAccount account() {
        return new ConnectedAccount(
                UUID.randomUUID(),
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                "v1:encrypted-access",
                "v1:encrypted-refresh",
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1),
                List.of(GmailOAuthScopes.GMAIL_METADATA),
                1);
    }

    private ConnectedAccountResponse response(String email) {
        return response(email, ConnectedAccountStatus.CONNECTED);
    }

    private ConnectedAccountResponse response(String email, ConnectedAccountStatus status) {
        return new ConnectedAccountResponse(
                UUID.randomUUID(),
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                email,
                List.of(GmailOAuthScopes.GMAIL_METADATA),
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1),
                status,
                OffsetDateTime.now(ZoneOffset.UTC));
    }
}
