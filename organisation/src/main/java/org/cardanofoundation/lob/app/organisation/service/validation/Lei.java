package org.cardanofoundation.lob.app.organisation.service.validation;

import java.math.BigInteger;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

/**
 * ISO 17442 Legal Entity Identifier: 18 upper-case letters or digits followed by two check digits
 * (ISO 7064 MOD 97-10, the same scheme as IBAN). The check digits catch most typos, which a plain
 * format check would let through.
 */
public final class Lei {

    private static final Pattern FORMAT = Pattern.compile("[A-Z0-9]{18}[0-9]{2}");
    private static final BigInteger NINETY_SEVEN = BigInteger.valueOf(97);

    private Lei() {
    }

    public static boolean isValid(@Nullable String lei) {
        if (lei == null || !FORMAT.matcher(lei).matches()) {
            return false;
        }
        StringBuilder digits = new StringBuilder(40);
        for (char c : lei.toCharArray()) {
            // Letters count as 10..35, digits as themselves.
            digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
        }

        return new BigInteger(digits.toString()).mod(NINETY_SEVEN).intValue() == 1;
    }

    /** Trims and upper-cases what a user typed, so "  5493001kjtiigc8y1r12 " is accepted. */
    @Nullable
    public static String normalise(@Nullable String lei) {
        if (lei == null || lei.isBlank()) {
            return null;
        }

        return lei.trim().toUpperCase(Locale.ROOT);
    }

}
