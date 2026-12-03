package com.unifiedsupportinbox.mail.internal;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.util.Locale;
import java.util.regex.Pattern;

/** Strict single-address validation: no display names, groups, whitespace or header injection. */
final class MailAddresses {

    private static final Pattern SIMPLE = Pattern.compile("[^\\s@<>\"(),;:\\\\\\[\\]]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,62}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,62}[A-Za-z0-9])?)+");

    private MailAddresses() {
    }

    static boolean valid(String value) {
        if (value == null || value.length() > 320 || !SIMPLE.matcher(value).matches()) return false;
        try {
            InternetAddress address = new InternetAddress(value, true);
            address.validate();
            return value.equals(address.getAddress()) && address.getPersonal() == null;
        } catch (AddressException exception) {
            return false;
        }
    }

    static String normalize(String value) {
        return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
    }
}
