package com.fluxisai.gmail;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/gmail/sync")
public class GmailSyncController {

    private final GmailSyncService syncService;

    public GmailSyncController(GmailSyncService syncService) {
        this.syncService = syncService;
    }

    @PostMapping
    @Operation(summary = "Sync Gmail metadata now (synchronous, limited by the per-run cap)")
    @SecurityRequirement(name = "sessionCookie")
    public ResponseEntity<GmailSyncResult> sync() {
        return ResponseEntity.ok(syncService.syncCurrentUser());
    }

    @GetMapping("/status")
    @Operation(summary = "Get the last Gmail sync of the current connection")
    @SecurityRequirement(name = "sessionCookie")
    public ResponseEntity<GmailSyncStatusResponse> status() {
        return syncService.currentUserStatus()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @ExceptionHandler(GmailSyncUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleUnavailable(GmailSyncUnavailableException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getReason().message());
        problem.setTitle("Conflicto");
        problem.setProperty("code", exception.getReason().name());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem);
    }
}
