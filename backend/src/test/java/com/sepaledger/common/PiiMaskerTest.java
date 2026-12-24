package com.sepaledger.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PiiMaskerTest {

    @Test
    void masksGermanIbanKeepingPrefixAndLastFour() {
        String masked = PiiMasker.maskIban("DE89 3704 0044 0532 0130 00");
        assertThat(masked).isEqualTo("DE89 **** **** **** **30 00");
    }

    @Test
    void handlesShortOrNullValuesSafely() {
        assertThat(PiiMasker.maskIban("DE12")).isEqualTo("****");
        assertThat(PiiMasker.maskIban(null)).isEqualTo("****");
    }

    @Test
    void redactsEmbeddedEmailsAndIbans() {
        String input = "Transfer to DE89370400440532013000 notified alice.mueller@acme.de";
        String redacted = PiiMasker.redactText(input);
        assertThat(redacted)
            .contains("DE89 **** **** **** **30 00")
            .contains("a***@acme.de")
            .doesNotContain("DE89370400440532013000")
            .doesNotContain("alice.mueller@acme.de");
    }
}
