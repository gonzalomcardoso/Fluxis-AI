package com.fluxisai.gmail;

/** Why a sync was refused before any Google call ({@code 409}). */
public enum GmailSyncUnavailableReason {
    NOT_CONNECTED("No hay ninguna cuenta de Google conectada."),
    REAUTH_REQUIRED("Hay que reautorizar la cuenta de Google antes de sincronizar."),
    SYNC_IN_PROGRESS("Ya hay una sincronización en curso.");

    private final String message;

    GmailSyncUnavailableReason(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
