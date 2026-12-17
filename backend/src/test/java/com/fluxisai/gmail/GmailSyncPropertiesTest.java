package com.fluxisai.gmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class GmailSyncPropertiesTest {

    @Test
    void defaultsAreTheApprovedValues() {
        GmailSyncProperties properties = new GmailSyncProperties(null, null, null, null, null);

        assertThat(properties.maxMessagesPerRun()).isEqualTo(200);
        assertThat(properties.pageSize()).isEqualTo(100);
        assertThat(properties.retentionDays()).isEqualTo(90);
        assertThat(properties.retention()).isEqualTo(Duration.ofDays(90));
    }

    @Test
    void capCannotExceedTheHardMaximumOf500() {
        assertThat(new GmailSyncProperties(500, null, null, null, null).maxMessagesPerRun()).isEqualTo(500);
        assertThatThrownBy(() -> new GmailSyncProperties(501, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GmailSyncProperties(0, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pageSizeAndRetentionMustBeInRange() {
        assertThatThrownBy(() -> new GmailSyncProperties(null, 501, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GmailSyncProperties(null, null, 0, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
