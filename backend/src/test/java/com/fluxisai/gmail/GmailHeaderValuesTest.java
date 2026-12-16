package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GmailHeaderValuesTest {

    @Test
    void splitsNameAndAddress() {
        GmailHeaderValues.Sender sender = GmailHeaderValues.parseFrom("\"Sender, Synthetic\" <sender@example.test>");

        assertThat(sender.address()).isEqualTo("sender@example.test");
        assertThat(sender.name()).isEqualTo("Sender, Synthetic");
        assertThat(sender.toString()).doesNotContain("example.test", "Synthetic");
    }

    @Test
    void bareAddressHasNoName() {
        GmailHeaderValues.Sender sender = GmailHeaderValues.parseFrom("  sender@example.test ");

        assertThat(sender.address()).isEqualTo("sender@example.test");
        assertThat(sender.name()).isNull();
    }

    @Test
    void missingOrBlankHeadersAreNull() {
        assertThat(GmailHeaderValues.parseFrom(null).address()).isNull();
        assertThat(GmailHeaderValues.parseFrom("   ").address()).isNull();
        assertThat(GmailHeaderValues.subject("\u0000 ")).isNull();
    }

    @Test
    void truncatesToTheColumnLengthInCharactersWithoutSplittingASurrogatePair() {
        String subject = "😀".repeat(GmailHeaderValues.MAX_SUBJECT + 10);

        String stored = GmailHeaderValues.subject(subject);

        assertThat(stored.codePointCount(0, stored.length())).isEqualTo(GmailHeaderValues.MAX_SUBJECT);
        assertThat(Character.isHighSurrogate(stored.charAt(stored.length() - 1))).isFalse();
    }

    @Test
    void dropsNulCharactersThatPostgreSqlRejects() {
        assertThat(GmailHeaderValues.subject("Synthetic\u0000 subject")).isEqualTo("Synthetic subject");
    }
}
