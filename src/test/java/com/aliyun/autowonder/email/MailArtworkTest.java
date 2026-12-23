package com.aliyun.autowonder.email;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MailArtworkTest {
    @Test
    void unreadableArtworkDegradesToEmpty() {
        assertThat(MailArtwork.tinted("unreadable", "#0064c8")).isEmpty();
    }

    @Test
    void unsupportedEncodingDegradesToEmpty() {
        assertThat(MailArtwork.tinted("flight", "#0064c8", "unsupported")).isEmpty();
    }
}
