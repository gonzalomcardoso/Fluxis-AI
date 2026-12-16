package com.fluxisai.gmail;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.fluxisai.common.error.ConflictException;
import com.fluxisai.common.error.GlobalExceptionHandler;
import com.fluxisai.common.error.InvalidRequestException;
import com.fluxisai.common.security.CurrentUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(GmailOAuthController.class)
@AutoConfigureMockMvc
@Import(GlobalExceptionHandler.class)
@WithMockUser
@TestPropertySource(properties = "APP_FRONTEND_URL=http://frontend.example.test:5173")
@ExtendWith(OutputCaptureExtension.class)
class GmailOAuthControllerTest {

    private static final UUID USER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final String ERROR_REDIRECT = "http://frontend.example.test:5173/correo?gmail=error";
    private static final String MISSING_SCOPES_REDIRECT =
            "http://frontend.example.test:5173/correo?gmail=missing_scopes";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GmailOAuthService oauthService;

    @MockitoBean
    private CurrentUser currentUser;

    @BeforeEach
    void setUpCurrentUser() {
        when(currentUser.id()).thenReturn(USER_ID);
    }

    @Test
    void startRedirectsToTheGoogleAuthorizationUri() throws Exception {
        URI authorizationUri = URI.create("https://accounts.google.com/o/oauth2/v2/auth?state=test");
        when(oauthService.startAuthorization()).thenReturn(authorizationUri);

        mockMvc.perform(get("/api/gmail/oauth/start"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", authorizationUri.toString()))
                .andExpect(content().string(""));

        verify(oauthService).startAuthorization();
    }

    @Test
    void startConfigurationErrorReturnsSafeInternalError() throws Exception {
        when(oauthService.startAuthorization())
                .thenThrow(new IllegalStateException("SENTINEL-CONFIG"));

        mockMvc.perform(get("/api/gmail/oauth/start"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("SENTINEL-CONFIG"))));
    }

    @Test
    void callbackSuccessRedirectsToConfiguredFrontendRoute() throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenReturn(response());

        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code")
                        .param("state", "state-value"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=connected"));

        verify(oauthService).completeAuthorization("auth-code", "state-value");
    }

    @Test
    void callbackWithGoogleErrorRedirectsWithoutCallingService() throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("error", "access_denied"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=error"));

        verifyNoInteractions(oauthService);
    }

    @Test
    void callbackWithMissingParametersRedirectsWithoutCallingService() throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=error"));

        verifyNoInteractions(oauthService);
    }

    @Test
    void callbackInvalidStateRedirectsToError() throws Exception {
        when(oauthService.completeAuthorization("auth-code", "bad-state"))
                .thenThrow(new InvalidRequestException("OAuth authorization request is invalid or expired"));

        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code")
                        .param("state", "bad-state"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=error"));
    }

    @Test
    void callbackInternalErrorDoesNotExposeSensitiveInformation() throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new RuntimeException("SENTINEL-INTERNAL"));

        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code")
                        .param("state", "state-value"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=error"))
                .andExpect(content().string(""));
    }

    @Test
    void callbackDoesNotAllowArbitraryRedirectDestination() throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenReturn(response());

        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code")
                        .param("state", "state-value")
                        .param("redirect", "https://evil.example.test"))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        "Location",
                        "http://frontend.example.test:5173/correo?gmail=connected"));
    }

    @Test
    void successfulCallbackLogsNoRejection(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenReturn(response());

        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code")
                        .param("state", "state-value"))
                .andExpect(status().isFound());

        assertThat(callbackLogLines(output)).isEmpty();
    }

    @Test
    void googleErrorLogsOneWarningWithTheAllowListedError(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("error", "access_denied")
                        .param("error_description", "sentinel-description")
                        .param("state", "state-value"))
                .andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=google_error error=access_denied userId=" + USER_ID);
        assertThat(output.getAll()).doesNotContain("sentinel-description");
    }

    @Test
    void unknownGoogleErrorIsLoggedAsOther(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("error", "forged\nreason=connected"))
                .andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=google_error error=other");
        assertThat(output.getAll()).doesNotContain("forged");
    }

    @Test
    void missingCodeOrStateLogsOneWarning(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "auth-code"))
                .andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=missing_code_or_state userId=" + USER_ID);
    }

    @Test
    void consumedStateLogsOneWarning(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new GmailCallbackRejectedException(
                        GmailCallbackRejectionReason.INVALID_OR_CONSUMED_STATE,
                        "OAuth authorization request is invalid or expired"));

        performCallback().andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=invalid_or_consumed_state userId=" + USER_ID);
    }

    @Test
    void scopesNotGrantedByGoogleLogOneWarningWithTheScopeNames(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new GmailCallbackRejectedException(
                        GmailCallbackRejectionReason.MISSING_GRANTED_SCOPES,
                        "Google did not grant required Gmail permissions",
                        new GmailScopeDiagnostics(
                                GmailOAuthScopes.BASELINE,
                                List.of(GmailOAuthScopes.EMAIL, GmailOAuthScopes.USERINFO_EMAIL,
                                        GmailOAuthScopes.OPENID))));

        // P22: own result for the panel; the WARN line below is unchanged.
        performCallback()
                .andExpect(status().isFound())
                .andExpect(header().string("Location", MISSING_SCOPES_REDIRECT))
                .andExpect(content().string(""));

        assertSingleRejection(output, "WARN", "reason=missing_granted_scopes "
                + "requestedScopes=openid,email,gmail.metadata "
                + "grantedScopes=email,userinfo.email,openid "
                + "missingScopes=gmail.metadata userId=" + USER_ID);
    }

    @Test
    void scopesMissingFromTheSavedRequestLogOneWarningWithTheScopeNames(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new GmailCallbackRejectedException(
                        GmailCallbackRejectionReason.MISSING_REQUESTED_SCOPES,
                        "OAuth authorization request is missing required Gmail permissions",
                        GmailScopeDiagnostics.requestedOnly(
                                List.of(GmailOAuthScopes.OPENID, GmailOAuthScopes.EMAIL))));

        performCallback().andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=missing_requested_scopes "
                + "requestedScopes=openid,email "
                + "grantedScopes=not_exchanged "
                + "missingScopes=gmail.metadata userId=" + USER_ID);
    }

    @Test
    void scopeRejectionNeverLogsValuesThatAreNotScopeNames(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new GmailCallbackRejectedException(
                        GmailCallbackRejectionReason.MISSING_GRANTED_SCOPES,
                        "Google did not grant required Gmail permissions",
                        new GmailScopeDiagnostics(
                                GmailOAuthScopes.BASELINE,
                                List.of("person@example.test", "ya29.synthetic-access-token",
                                        "auth-code", "state-value"))));

        performCallback().andExpect(header().string("Location", MISSING_SCOPES_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=missing_granted_scopes "
                + "requestedScopes=openid,email,gmail.metadata grantedScopes=other "
                + "missingScopes=openid,email,gmail.metadata");
        assertThat(output.getAll()).doesNotContain("ya29");
    }

    @Test
    void everyOtherCallbackRejectionReasonKeepsTheGenericErrorRedirect() throws Exception {
        for (GmailCallbackRejectionReason reason : GmailCallbackRejectionReason.values()) {
            if (reason == GmailCallbackRejectionReason.MISSING_GRANTED_SCOPES) {
                continue;
            }
            doThrow(new GmailCallbackRejectedException(reason, "Synthetic rejection"))
                    .when(oauthService).completeAuthorization("auth-code", "state-value");

            performCallback()
                    .andExpect(status().isFound())
                    .andExpect(header().string("Location", ERROR_REDIRECT));
        }
    }

    @Test
    void differentAccountLogsOneConflictWarning(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new ConflictException("The connected Google account cannot be replaced"));

        performCallback().andExpect(header().string(
                "Location", "http://frontend.example.test:5173/correo?gmail=conflict"));

        assertSingleRejection(output, "WARN", "reason=conflict userId=" + USER_ID);
    }

    @Test
    void tokenExchangeFailureLogsTheGoogleErrorCode(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new GoogleOAuthException(GoogleOAuthErrorCode.INVALID_GRANT, "Google rejected the grant"));

        performCallback().andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=google_oauth_error errorCode=INVALID_GRANT userId=" + USER_ID);
    }

    @Test
    void unexpectedFailureLogsOneErrorWithoutExceptionMessages(CapturedOutput output) throws Exception {
        when(oauthService.completeAuthorization("auth-code", "state-value"))
                .thenThrow(new IllegalStateException("Failing row contains (person@example.test, google-sub-123)",
                        new RuntimeException("SENTINEL-CAUSE")));

        performCallback().andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "ERROR", "reason=unexpected userId=" + USER_ID);
        assertThat(output.getAll())
                .contains("RedactedException: java.lang.IllegalStateException")
                .contains("RedactedException: java.lang.RuntimeException")
                .doesNotContain("SENTINEL-CAUSE")
                .doesNotContain("google-sub-123");
    }

    @Test
    void unknownUserIsLoggedAsUnknown(CapturedOutput output) throws Exception {
        when(currentUser.id()).thenThrow(new IllegalStateException("no user"));

        mockMvc.perform(get("/api/gmail/oauth/callback"))
                .andExpect(header().string("Location", ERROR_REDIRECT));

        assertSingleRejection(output, "WARN", "reason=missing_code_or_state userId=unknown");
    }

    private org.springframework.test.web.servlet.ResultActions performCallback() throws Exception {
        return mockMvc.perform(get("/api/gmail/oauth/callback")
                .param("code", "auth-code")
                .param("state", "state-value"));
    }

    private static List<String> callbackLogLines(CapturedOutput output) {
        return output.getAll().lines()
                .filter(line -> line.contains("Gmail OAuth callback"))
                .toList();
    }

    private static void assertSingleRejection(CapturedOutput output, String level, String expected) {
        List<String> lines = callbackLogLines(output);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).contains(level).contains(expected);
        assertThat(output.getAll())
                .doesNotContain("auth-code")
                .doesNotContain("state-value")
                .doesNotContain("person@example.test");
    }

    private ConnectedAccountResponse response() {
        return new ConnectedAccountResponse(
                java.util.UUID.randomUUID(),
                ConnectedAccountProvider.GOOGLE,
                "google-sub-123",
                "person@example.test",
                GmailOAuthScopes.BASELINE,
                null,
                ConnectedAccountStatus.CONNECTED,
                java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
    }
}