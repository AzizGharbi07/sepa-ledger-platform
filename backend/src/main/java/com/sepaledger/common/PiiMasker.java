package com.sepaledger.common;

import java.util.regex.Pattern;

/**
 * Redacts personal and banking identifiers before persisting audit logs or writing application logs.
 */
public final class PiiMasker {

    private static final Pattern EMAIL_PATTERN =
        Pattern.compile("([a-zA-Z0-9._%+-])[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");
    private static final Pattern IBAN_IN_TEXT_PATTERN =
        Pattern.compile("\\b([A-Z]{2}[0-9]{2}[A-Z0-9]{11,30})\\b");

    private PiiMasker() {
    }

    public static String maskIban(String rawIban) {
        String normalized = IbanValidator.normalize(rawIban);
        if (normalized.length() < 8) {
            return "****";
        }
        String prefix = normalized.substring(0, 4);
        String suffix = normalized.substring(normalized.length() - 4);
        int maskedLen = normalized.length() - 8;
        String maskedMiddle = "*".repeat(maskedLen);
        String combined = prefix + maskedMiddle + suffix;
        return formatInGroupsOfFour(combined);
    }

    public static String redactText(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String redactedEmails = EMAIL_PATTERN.matcher(input).replaceAll("$1***$2");
        return IBAN_IN_TEXT_PATTERN.matcher(redactedEmails)
            .replaceAll(match -> maskIban(match.group(1)));
    }

    private static String formatInGroupsOfFour(String value) {
        StringBuilder sb = new StringBuilder(value.length() + (value.length() / 4));
        for (int i = 0; i < value.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append(' ');
            }
            sb.append(value.charAt(i));
        }
        return sb.toString();
    }
}
