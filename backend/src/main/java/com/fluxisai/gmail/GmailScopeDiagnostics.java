package com.fluxisai.gmail;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Scope names involved in a rejected Gmail OAuth callback, for the WARN log line.
 *
 * <p>Only OAuth scope names are kept. They are public identifiers and carry no personal
 * data, but the values come from outside (the saved request and Google's token response),
 * so they are written to the log only through an allowlist: any other value is logged as
 * {@code other}. Codes, states, tokens and emails can therefore never reach the log
 * through this type.</p>
 *
 * @param requested scopes saved in the authorization request
 * @param granted scopes in Google's token response, as Google returned them; {@code null}
 *                when the code was not exchanged
 */
public record GmailScopeDiagnostics(List<String> requested, List<String> granted) {

    static final String NOT_EXCHANGED = "not_exchanged";
    static final String NONE = "none";
    static final String OTHER = "other";

    private static final String GOOGLE_SCOPE_PREFIX = "https://www.googleapis.com/auth/";

    private static final Set<String> LOGGABLE_SCOPES = Set.of(
            "openid",
            "email",
            "profile",
            "userinfo.email",
            "userinfo.profile",
            "gmail.metadata",
            "gmail.readonly",
            "gmail.labels",
            "gmail.modify",
            "gmail.compose",
            "gmail.send",
            "gmail.insert",
            "gmail.settings.basic");

    private static final Map<String, String> FULL_URL_SCOPES = Map.of(
            "https://mail.google.com/", "mail.google.com");

    public GmailScopeDiagnostics {
        requested = requested == null ? List.of() : copyWithoutNulls(requested);
        granted = granted == null ? null : copyWithoutNulls(granted);
    }

    static GmailScopeDiagnostics requestedOnly(List<String> requested) {
        return new GmailScopeDiagnostics(requested, null);
    }

    /** Baseline scopes absent from the checked list: the result of the validation. */
    List<String> missing() {
        List<String> checked = granted == null ? requested : granted;
        List<String> present = GmailOAuthScopes.normalize(checked);
        return GmailOAuthScopes.BASELINE.stream()
                .filter(scope -> !present.contains(scope))
                .toList();
    }

    String requestedForLog() {
        return forLog(requested);
    }

    String grantedForLog() {
        return granted == null ? NOT_EXCHANGED : forLog(granted);
    }

    String missingForLog() {
        return forLog(missing());
    }

    static String forLog(List<String> scopes) {
        if (scopes.isEmpty()) {
            return NONE;
        }
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String scope : scopes) {
            names.add(loggableName(scope));
        }
        return String.join(",", names);
    }

    private static String loggableName(String scope) {
        String value = scope.trim();
        String fullUrlName = FULL_URL_SCOPES.get(value);
        if (fullUrlName != null) {
            return fullUrlName;
        }
        String name = value.startsWith(GOOGLE_SCOPE_PREFIX)
                ? value.substring(GOOGLE_SCOPE_PREFIX.length())
                : value;
        return LOGGABLE_SCOPES.contains(name) ? name : OTHER;
    }

    private static List<String> copyWithoutNulls(List<String> scopes) {
        List<String> copy = new ArrayList<>();
        for (String scope : scopes) {
            if (scope != null && !scope.isBlank()) {
                copy.add(scope);
            }
        }
        return List.copyOf(copy);
    }
}
