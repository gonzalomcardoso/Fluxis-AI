package com.fluxisai.gmail;

/**
 * Normalizes the From and Subject header values before they are stored (PO decision D4).
 * Lengths follow the V18 columns and are counted in characters, as PostgreSQL does.
 */
final class GmailHeaderValues {

    static final int MAX_ADDRESS = 320;
    static final int MAX_NAME = 255;
    static final int MAX_SUBJECT = 998;

    private GmailHeaderValues() {
    }

    /** {@code "Name <address>"} or a bare address. */
    record Sender(String address, String name) {

        @Override
        public String toString() {
            return "Sender[redacted]";
        }
    }

    static Sender parseFrom(String header) {
        String value = clean(header);
        if (value == null) {
            return new Sender(null, null);
        }
        int open = value.lastIndexOf('<');
        int close = value.lastIndexOf('>');
        if (open >= 0 && close > open) {
            String address = clean(value.substring(open + 1, close));
            String name = clean(unquote(value.substring(0, open).trim()));
            return new Sender(truncate(address, MAX_ADDRESS), truncate(name, MAX_NAME));
        }
        return new Sender(truncate(value, MAX_ADDRESS), null);
    }

    static String subject(String header) {
        return truncate(clean(header), MAX_SUBJECT);
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).replace("\\\"", "\"");
        }
        return value;
    }

    /** Trims, drops NUL (PostgreSQL rejects it in text) and maps blank to {@code null}. */
    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.replace("\u0000", "").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    static String truncate(String value, int maxCharacters) {
        if (value == null || value.codePointCount(0, value.length()) <= maxCharacters) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCharacters));
    }
}
