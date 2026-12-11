package com.fluxisai.gmail;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Public connection metadata. It intentionally contains no OAuth credentials.
 *
 * <p>The fields exposed depend on the status, so a connection that is no longer
 * usable does not keep publishing identity data:
 * <ul>
 *   <li>{@code CONNECTED}: every field.</li>
 *   <li>{@code REAUTH_REQUIRED}: {@code accountEmail} only, so the user knows which
 *       Google identity must authorize again. {@code providerAccountId},
 *       {@code grantedScopes} and {@code tokenExpiresAt} are {@code null}.</li>
 *   <li>{@code REVOKED}: no identity data. {@code providerAccountId},
 *       {@code accountEmail}, {@code grantedScopes} and {@code tokenExpiresAt}
 *       are {@code null}.</li>
 * </ul>
 * {@code id}, {@code provider}, {@code status} and {@code connectedAt} are always present.
 */
public record ConnectedAccountResponse(
        UUID id,
        ConnectedAccountProvider provider,
        String providerAccountId,
        String accountEmail,
        List<String> grantedScopes,
        OffsetDateTime tokenExpiresAt,
        ConnectedAccountStatus status,
        OffsetDateTime connectedAt) {

    static ConnectedAccountResponse from(ConnectedAccount account) {
        ConnectedAccountStatus status = account.getStatus();
        boolean connected = status == ConnectedAccountStatus.CONNECTED;
        boolean identityVisible = connected || status == ConnectedAccountStatus.REAUTH_REQUIRED;
        return new ConnectedAccountResponse(
                account.getId(),
                account.getProvider(),
                connected ? account.getProviderAccountId() : null,
                identityVisible ? account.getAccountEmail() : null,
                connected ? account.getGrantedScopes() : null,
                connected ? account.getTokenExpiresAt() : null,
                status,
                account.getConnectedAt());
    }
}
