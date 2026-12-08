package com.fluxisai.gmail;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * OAuth scopes requested from Google. Keep this list minimal and request
 * broader scopes only through an explicit incremental-authorization flow.
 */
public final class GmailOAuthScopes {

    public static final String OPENID = "openid";
    public static final String EMAIL = "email";
    public static final String USERINFO_EMAIL = "https://www.googleapis.com/auth/userinfo.email";
    public static final String GMAIL_METADATA = "https://www.googleapis.com/auth/gmail.metadata";

    /**
     * Broader scope required later for label changes and archiving. It must be
     * requested only after the user opts in to Gmail organization actions.
     */
    public static final String GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify";

    /**
     * Scope for draft creation in a later phase. The application never asks for
     * gmail.send or full-mailbox access.
     */
    public static final String GMAIL_COMPOSE = "https://www.googleapis.com/auth/gmail.compose";

    public static final List<String> BASELINE = List.of(OPENID, EMAIL, GMAIL_METADATA);

    /**
     * Converts Google's equivalent email scope alias to the application's
     * canonical representation without adding any scope that was not granted.
     */
    public static List<String> normalize(List<String> scopes) {
        if (scopes == null) {
            return List.of();
        }

        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String scope : scopes) {
            if (scope == null || scope.isBlank()) {
                continue;
            }
            String value = scope.trim();
            normalized.add(USERINFO_EMAIL.equals(value) ? EMAIL : value);
        }
        return List.copyOf(normalized);
    }

    public static boolean containsBaseline(List<String> scopes) {
        return normalize(scopes).containsAll(BASELINE);
    }

    private GmailOAuthScopes() {
    }
}
