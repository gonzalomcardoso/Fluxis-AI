package com.fluxisai.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fluxisai.PostgreSqlIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Regression test for the DEV profile: the Gmail OAuth callback URL carries the
 * single-use authorization {@code code} and the {@code state}, so no logger may write
 * the request URL with its query string. Spring Security at DEBUG did exactly that
 * ("Securing GET /api/gmail/oauth/callback?code=…&state=…").
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@ExtendWith(OutputCaptureExtension.class)
class DevProfileCallbackLoggingIT extends PostgreSqlIntegrationTestSupport {

    private static final String CODE = "SYNTHETIC-DEV-CODE-4f1c";
    private static final String STATE = "SYNTHETIC-DEV-STATE-9a7e";
    private static final String CALLBACK = "/api/gmail/oauth/callback";

    // The URL is built with its query string on purpose: Spring Security logs the query
    // string, and MockMvc's param() alone does not set one.
    @Autowired
    private MockMvc mockMvc;

    // Keeps the DEV seed users out of the shared test database.
    @MockitoBean
    private DevDataSeeder devDataSeeder;

    @Test
    void devProfileDoesNotLogSpringSecurityAtDebug() {
        assertThat(LoggerFactory.getLogger("org.springframework.security").isDebugEnabled()).isFalse();
        assertThat(LoggerFactory.getLogger("org.springframework.security.web.FilterChainProxy").isDebugEnabled())
                .isFalse();
    }

    @Test
    void unauthenticatedCallbackDoesNotLogTheCodeOrTheState(CapturedOutput output) throws Exception {
        mockMvc.perform(get(CALLBACK + "?code=" + CODE + "&state=" + STATE));

        assertThat(output.getAll()).doesNotContain(CODE).doesNotContain(STATE);
    }

    @Test
    void authenticatedCallbackDoesNotLogTheCodeOrTheState(CapturedOutput output) throws Exception {
        mockMvc.perform(get(CALLBACK + "?code=" + CODE + "&state=" + STATE).with(user("dev-it")));

        assertThat(output.getAll()).doesNotContain(CODE).doesNotContain(STATE);
    }

    @Test
    void googleErrorCallbackDoesNotLogTheState(CapturedOutput output) throws Exception {
        mockMvc.perform(get(CALLBACK + "?error=access_denied&state=" + STATE).with(user("dev-it")));

        assertThat(output.getAll()).doesNotContain(STATE);
    }
}
