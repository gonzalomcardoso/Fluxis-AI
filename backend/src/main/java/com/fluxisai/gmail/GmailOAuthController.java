package com.fluxisai.gmail;

import java.net.URI;
import java.util.Set;

import com.fluxisai.common.error.ConflictException;
import com.fluxisai.common.error.InvalidRequestException;
import com.fluxisai.common.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api/gmail/oauth")
public class GmailOAuthController {

    private static final Logger LOGGER = LoggerFactory.getLogger(GmailOAuthController.class);

    /**
     * OAuth 2.0 and OpenID Connect error codes that may be logged as they are. Anything
     * else is logged as "other", so a crafted callback cannot write free text to the logs.
     */
    private static final Set<String> LOGGABLE_GOOGLE_ERRORS = Set.of(
            "access_denied",
            "invalid_request",
            "invalid_scope",
            "unauthorized_client",
            "unsupported_response_type",
            "server_error",
            "temporarily_unavailable",
            "interaction_required",
            "login_required",
            "consent_required",
            "account_selection_required",
            "admin_policy_enforced",
            "org_internal");

    private final GmailOAuthService oauthService;
    private final CurrentUser currentUser;
    private final String frontendBaseUrl;

    public GmailOAuthController(
            GmailOAuthService oauthService,
            CurrentUser currentUser,
            @Value("${APP_FRONTEND_URL:http://localhost:5173}") String frontendBaseUrl) {
        this.oauthService = oauthService;
        this.currentUser = currentUser;
        this.frontendBaseUrl = frontendBaseUrl;
    }

    @GetMapping("/start")
    @Operation(summary = "Start the Gmail OAuth flow")
    @SecurityRequirement(name = "sessionCookie")
    public ResponseEntity<Void> start() {
        URI authorizationUri = oauthService.startAuthorization();
        return ResponseEntity.status(HttpStatus.FOUND).location(authorizationUri).build();
    }

    @GetMapping("/callback")
    @Operation(summary = "Complete the Gmail OAuth flow")
    @SecurityRequirement(name = "sessionCookie")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error) {
        if (error != null) {
            LOGGER.warn("Gmail OAuth callback rejected: reason={} error={} userId={}",
                    GmailCallbackRejectionReason.GOOGLE_ERROR.code(), loggableGoogleError(error), userIdForLog());
            return redirect("error");
        }
        if (isBlank(code) || isBlank(state)) {
            warnRejected(GmailCallbackRejectionReason.MISSING_CODE_OR_STATE);
            return redirect("error");
        }

        try {
            oauthService.completeAuthorization(code, state);
            return redirect("connected");
        } catch (ConflictException exception) {
            warnRejected(GmailCallbackRejectionReason.CONFLICT);
            return redirect("conflict");
        } catch (GmailCallbackRejectedException exception) {
            exception.scopes().ifPresentOrElse(
                    scopes -> warnScopesRejected(exception.reason(), scopes),
                    () -> warnRejected(exception.reason()));
            // P22: only "Google did not grant the Gmail scope" gets its own result, so the
            // panel can tell the user to tick the Gmail checkbox. The rejection itself is
            // unchanged; every other reason keeps the generic error.
            return redirect(exception.reason() == GmailCallbackRejectionReason.MISSING_GRANTED_SCOPES
                    ? "missing_scopes"
                    : "error");
        } catch (GoogleOAuthException exception) {
            LOGGER.warn("Gmail OAuth callback rejected: reason={} errorCode={} userId={}",
                    GmailCallbackRejectionReason.GOOGLE_OAUTH_ERROR.code(), exception.getErrorCode(), userIdForLog());
            return redirect("error");
        } catch (InvalidRequestException exception) {
            warnRejected(GmailCallbackRejectionReason.INVALID_REQUEST);
            return redirect("error");
        } catch (RuntimeException exception) {
            LOGGER.error("Gmail OAuth callback failed: reason={} userId={}",
                    GmailCallbackRejectionReason.UNEXPECTED.code(), userIdForLog(), withoutMessages(exception));
            return redirect("error");
        }
    }

    private void warnRejected(GmailCallbackRejectionReason reason) {
        LOGGER.warn("Gmail OAuth callback rejected: reason={} userId={}", reason.code(), userIdForLog());
    }

    /**
     * Scope rejections also log what Fluxis asked for, what Google granted and which
     * baseline scopes were missing. Scope names only, filtered by an allowlist.
     */
    private void warnScopesRejected(GmailCallbackRejectionReason reason, GmailScopeDiagnostics scopes) {
        LOGGER.warn("Gmail OAuth callback rejected: reason={} requestedScopes={} grantedScopes={} "
                        + "missingScopes={} userId={}",
                reason.code(),
                scopes.requestedForLog(),
                scopes.grantedForLog(),
                scopes.missingForLog(),
                userIdForLog());
    }

    /**
     * Keeps the exception types and stack frames but drops every message. Messages of
     * unexpected exceptions are not under our control: a PostgreSQL constraint violation,
     * for example, quotes the failing row, which would put the email and subject in the logs.
     */
    static Throwable withoutMessages(Throwable throwable) {
        return withoutMessages(throwable, 0);
    }

    private static Throwable withoutMessages(Throwable throwable, int depth) {
        if (throwable == null || depth >= 10) {
            return null;
        }
        RedactedException copy = new RedactedException(
                throwable.getClass().getName(), withoutMessages(throwable.getCause(), depth + 1));
        copy.setStackTrace(throwable.getStackTrace());
        return copy;
    }

    /** Carries only the original exception type; its message is never kept. */
    static final class RedactedException extends RuntimeException {

        RedactedException(String originalType, Throwable cause) {
            super(originalType, cause, false, true);
        }
    }

    private static String loggableGoogleError(String error) {
        return LOGGABLE_GOOGLE_ERRORS.contains(error) ? error : "other";
    }

    private String userIdForLog() {
        try {
            return String.valueOf(currentUser.id());
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private ResponseEntity<Void> redirect(String result) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(frontendRedirect(result))
                .build();
    }

    static final String GMAIL_PAGE_PATH = "/correo";

    private URI frontendRedirect(String result) {
        URI base = URI.create(frontendBaseUrl);
        if (!("http".equals(base.getScheme()) || "https".equals(base.getScheme()))
                || base.getHost() == null || base.getHost().isBlank()) {
            throw new IllegalStateException("Frontend URL is invalid");
        }

        UriComponentsBuilder builder = UriComponentsBuilder.newInstance()
                .scheme(base.getScheme())
                .host(base.getHost());
        if (base.getPort() >= 0) {
            builder.port(base.getPort());
        }
        // The Gmail panel lives on its own page (Day 17 phase 3, decision 5). Only the app
        // route changes: the redirect URI registered at Google is still the backend callback.
        return builder.path(GMAIL_PAGE_PATH)
                .queryParam("gmail", result)
                .build()
                .toUri();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}