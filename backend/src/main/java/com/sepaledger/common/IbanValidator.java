package com.sepaledger.common;

import java.math.BigInteger;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Validates and normalizes ISO 13616 IBAN strings using MOD-97-10 checksum verification.
 */
public final class IbanValidator {

    private static final Pattern BASIC_IBAN_PATTERN = Pattern.compile("^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$");
    private static final BigInteger NINETY_SEVEN = BigInteger.valueOf(97);
    private static final int DE_IBAN_LENGTH = 22;

    private IbanValidator() {
    }

    public static String normalize(String rawIban) {
        if (rawIban == null) {
            return "";
        }
        return rawIban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    public static boolean isValid(String rawIban) {
        String normalized = normalize(rawIban);
        if (!BASIC_IBAN_PATTERN.matcher(normalized).matches()) {
            return false;
        }
        if (normalized.startsWith("DE") && normalized.length() != DE_IBAN_LENGTH) {
            return false;
        }

        String rearranged = normalized.substring(4) + normalized.substring(0, 4);
        StringBuilder numeric = new StringBuilder(rearranged.length() * 2);
        for (int i = 0; i < rearranged.length(); i++) {
            char ch = rearranged.charAt(i);
            if (Character.isDigit(ch)) {
                numeric.append(ch);
            } else if (ch >= 'A' && ch <= 'Z') {
                numeric.append(ch - 'A' + 10);
            } else {
                return false;
            }
        }
        return new BigInteger(numeric.toString()).mod(NINETY_SEVEN).intValue() == 1;
    }

    public static String validateAndNormalize(String rawIban) {
        String normalized = normalize(rawIban);
        if (!isValid(normalized)) {
            throw new DomainValidationException("INVALID_IBAN", "Invalid SEPA IBAN checksum or format");
        }
        return normalized;
    }
}
