package com.fluxisai.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import com.fluxisai.PostgreSqlIntegrationTestSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class GmailOAuthCallbackUnauthenticatedIT extends PostgreSqlIntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void callbackWithoutSessionReturns401AndLogsOnlyBooleans(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .param("code", "sentinel-auth-code")
                        .param("state", "sentinel-state-value"))
                .andExpect(status().isUnauthorized());

        List<String> lines = callbackLogLines(output);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .contains("WARN")
                .contains("status=401 reason=unauthenticated "
                        + "hasSessionCookie=false hasCode=true hasState=true hasError=false");
        assertThat(output.getAll())
                .doesNotContain("sentinel-auth-code")
                .doesNotContain("sentinel-state-value");
    }

    @Test
    void callbackWithAnExpiredSessionCookieReportsTheCookieWithoutItsValue(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/oauth/callback")
                        .cookie(new Cookie("JSESSIONID", "sentinel-session-id"))
                        .with(request -> {
                            request.setRequestedSessionId("sentinel-session-id");
                            return request;
                        })
                        .param("error", "access_denied"))
                .andExpect(status().isUnauthorized());

        List<String> lines = callbackLogLines(output);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).contains(
                "hasSessionCookie=true hasCode=false hasState=false hasError=true");
        assertThat(output.getAll())
                .doesNotContain("sentinel-session-id")
                .doesNotContain("access_denied");
    }

    @Test
    void otherUnauthenticatedApiRequestsAreNotLogged(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/api/gmail/connection/status"))
                .andExpect(status().isUnauthorized());

        assertThat(callbackLogLines(output)).isEmpty();
    }

    private static List<String> callbackLogLines(CapturedOutput output) {
        return output.getAll().lines()
                .filter(line -> line.contains("Gmail OAuth callback"))
                .toList();
    }
}
