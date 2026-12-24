package com.sepaledger.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IbanValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "DE89370400440532013000",
        "DE89 3704 0044 0532 0130 00",
        "de89 3704 0044 0532 0130 00",
        "FR1420041010050500013M02606",
        "NL91ABNA0417164300"
    })
    void acceptsValidEuropeanIbans(String iban) {
        assertThat(IbanValidator.isValid(iban)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "DE00370400440532013000",
        "DE8937040044053201300",
        "DE893704004405320130001",
        "INVALID_IBAN",
        "123456789012345"
    })
    void rejectsInvalidIbans(String iban) {
        assertThat(IbanValidator.isValid(iban)).isFalse();
    }

    @Test
    void validateAndNormalizeReturnsCompactUppercaseIban() {
        assertThat(IbanValidator.validateAndNormalize("de89 3704 0044 0532 0130 00"))
            .isEqualTo("DE89370400440532013000");
    }

    @Test
    void validateAndNormalizeThrowsDomainValidationException() {
        assertThatThrownBy(() -> IbanValidator.validateAndNormalize("DE00370400440532013000"))
            .isInstanceOf(DomainValidationException.class)
            .hasMessageContaining("checksum");
    }
}
