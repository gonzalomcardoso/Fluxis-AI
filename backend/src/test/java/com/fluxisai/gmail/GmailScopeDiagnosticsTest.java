package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class GmailScopeDiagnosticsTest {

    @Test
    void logsShortScopeNamesAndTheMissingBaselineScope() {
        GmailScopeDiagnostics scopes = new GmailScopeDiagnostics(
                GmailOAuthScopes.BASELINE,
                List.of(GmailOAuthScopes.EMAIL, GmailOAuthScopes.USERINFO_EMAIL, GmailOAuthScopes.OPENID));

        assertThat(scopes.requestedForLog()).isEqualTo("openid,email,gmail.metadata");
        assertThat(scopes.grantedForLog()).isEqualTo("email,userinfo.email,openid");
        assertThat(scopes.missingForLog()).isEqualTo("gmail.metadata");
    }

    @Test
    void savedRequestCheckHasNoGrantedScopesAndReportsWhatTheRequestMissed() {
        GmailScopeDiagnostics scopes = GmailScopeDiagnostics.requestedOnly(
                List.of(GmailOAuthScopes.OPENID, GmailOAuthScopes.EMAIL));

        assertThat(scopes.grantedForLog()).isEqualTo("not_exchanged");
        assertThat(scopes.missingForLog()).isEqualTo("gmail.metadata");
    }

    @Test
    void emptyGrantedScopesAreLoggedAsNone() {
        GmailScopeDiagnostics scopes = new GmailScopeDiagnostics(GmailOAuthScopes.BASELINE, List.of());

        assertThat(scopes.grantedForLog()).isEqualTo("none");
        assertThat(scopes.missingForLog()).isEqualTo("openid,email,gmail.metadata");
    }

    @Test
    void valuesThatAreNotKnownScopeNamesAreNeverLogged() {
        GmailScopeDiagnostics scopes = new GmailScopeDiagnostics(
                List.of("person@example.test", GmailOAuthScopes.OPENID),
                List.of(
                        "ya29.synthetic-access-token",
                        "https://www.googleapis.com/auth/unknown.scope state=abc",
                        "https://mail.google.com/",
                        GmailOAuthScopes.GMAIL_METADATA));

        String line = scopes.requestedForLog() + " " + scopes.grantedForLog();

        assertThat(scopes.requestedForLog()).isEqualTo("other,openid");
        assertThat(scopes.grantedForLog()).isEqualTo("other,mail.google.com,gmail.metadata");
        assertThat(line).doesNotContain("person@example.test", "ya29", "state=abc", "unknown.scope");
    }
}
