package com.fluxisai.gmail;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(GmailSyncController.class)
@AutoConfigureMockMvc
@WithMockUser
class GmailSyncControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GmailSyncService syncService;

    @Test
    void syncReturnsCountsOnly() throws Exception {
        when(syncService.syncCurrentUser()).thenReturn(new GmailSyncResult(
                "SUCCEEDED", GmailSyncMode.FULL, 200, 180, 20, 0, 0, 0, 0, true, null, 180,
                OffsetDateTime.of(2026, 12, 14, 10, 0, 0, 0, ZoneOffset.UTC)));

        mockMvc.perform(post("/api/gmail/sync").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.mode").value("FULL"))
                .andExpect(jsonPath("$.inserted").value(180))
                .andExpect(jsonPath("$.limitReached").value(true))
                .andExpect(jsonPath("$.storedMessages").value(180));
    }

    @Test
    void syncWithoutCsrfTokenIsRejected() throws Exception {
        mockMvc.perform(post("/api/gmail/sync"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(syncService);
    }

    @Test
    void refusedSyncAnswers409WithAStableCode() throws Exception {
        when(syncService.syncCurrentUser())
                .thenThrow(new GmailSyncUnavailableException(GmailSyncUnavailableReason.SYNC_IN_PROGRESS));

        mockMvc.perform(post("/api/gmail/sync").with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SYNC_IN_PROGRESS"))
                .andExpect(jsonPath("$.detail").value("Ya hay una sincronización en curso."));
    }

    @Test
    void statusWithoutConnectionIs204() throws Exception {
        when(syncService.currentUserStatus()).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/gmail/sync/status"))
                .andExpect(status().isNoContent());
    }

    @Test
    void statusReturnsTheLastRunAndTheLimits() throws Exception {
        when(syncService.currentUserStatus()).thenReturn(Optional.of(new GmailSyncStatusResponse(
                "SUCCEEDED", "INCREMENTAL", OffsetDateTime.of(2026, 12, 14, 10, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 12, 14, 10, 0, 0, 0, ZoneOffset.UTC), 3, 2, 1, false, null, 42, 200, 90)));

        mockMvc.perform(get("/api/gmail/sync/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storedMessages").value(42))
                .andExpect(jsonPath("$.maxMessagesPerRun").value(200))
                .andExpect(jsonPath("$.retentionDays").value(90));
    }
}
