package com.sepaledger.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HmacSignerTest {

    @Test
    void signsAndVerifiesPayload() {
        String sig = HmacSigner.sign("whsec_test_123", "1735000000", "{\"eventType\":\"TransferSettled\"}");
        assertThat(sig).startsWith("sha256=");
        assertThat(HmacSigner.verify("whsec_test_123", "1735000000", "{\"eventType\":\"TransferSettled\"}", sig)).isTrue();
    }

    @Test
    void rejectsTamperedPayloadOrWrongSecret() {
        String sig = HmacSigner.sign("whsec_test_123", "1735000000", "{\"amount\":\"100.00\"}");
        assertThat(HmacSigner.verify("whsec_wrong", "1735000000", "{\"amount\":\"100.00\"}", sig)).isFalse();
        assertThat(HmacSigner.verify("whsec_test_123", "1735000000", "{\"amount\":\"999.00\"}", sig)).isFalse();
        assertThat(HmacSigner.verify("whsec_test_123", "1735000000", "{\"amount\":\"100.00\"}", "invalid")).isFalse();
    }
}
