package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class GmailOAuthScopesTest {

    @Test
    void baselineContainsOnlyIdentityAndMetadataScopes() {
        assertThat(GmailOAuthScopes.BASELINE)
                .containsExactly(
                        GmailOAuthScopes.OPENID,
                        GmailOAuthScopes.EMAIL,
                        GmailOAuthScopes.GMAIL_METADATA)
                .doesNotContain(
                        GmailOAuthScopes.GMAIL_MODIFY,
                        GmailOAuthScopes.GMAIL_COMPOSE,
                        "https://www.googleapis.com/auth/gmail.send",
                        "https://www.googleapis.com/auth/gmail.readonly",
                        "https://mail.google.com/");
    }

    @Test
    void normalizesGoogleEmailAliasWithoutAddingMissingPermissions() {
        assertThat(GmailOAuthScopes.normalize(List.of(
                GmailOAuthScopes.OPENID,
                GmailOAuthScopes.USERINFO_EMAIL,
                GmailOAuthScopes.GMAIL_METADATA)))
                .containsExactlyElementsOf(GmailOAuthScopes.BASELINE);
        assertThat(GmailOAuthScopes.normalize(List.of(GmailOAuthScopes.USERINFO_EMAIL)))
                .containsExactly(GmailOAuthScopes.EMAIL);
    }

    @Test
    void recognizesOnlyCompleteBaselineAsSufficient() {
        assertThat(GmailOAuthScopes.containsBaseline(GmailOAuthScopes.BASELINE)).isTrue();
        assertThat(GmailOAuthScopes.containsBaseline(List.of(
                GmailOAuthScopes.OPENID,
                GmailOAuthScopes.USERINFO_EMAIL,
                GmailOAuthScopes.GMAIL_METADATA))).isTrue();
        assertThat(GmailOAuthScopes.containsBaseline(List.of(
                GmailOAuthScopes.OPENID,
                GmailOAuthScopes.EMAIL))).isFalse();
    }
}
