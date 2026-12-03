package com.unifiedsupportinbox.provider.email.internal;

import java.util.Locale;
import java.util.regex.Pattern;

/** Strict single-address handling for mailbox and sender addresses (no display names, lists or CR/LF). */
final class EmailAddresses {

    private static final Pattern ADDRESS = Pattern.compile(
            "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$");

    private EmailAddresses() {
    }

    static boolean valid(String value) {
        return value != null && value.length() <= 254 && ADDRESS.matcher(value.strip()).matches();
    }

    /** Returns the lower-cased address, or null when it is not one plain, valid address. */
    static String normalize(String value) {
        return valid(value) ? value.strip().toLowerCase(Locale.ROOT) : null;
    }
}
