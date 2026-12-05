package uz.minipolya.minipolya_backend.util;

import java.util.Optional;

/** A Telegram contact's phone, normalised to E.164 for Uzbekistan. */
public final class UzbekPhone {

    private UzbekPhone() {
    }

    /**
     * {@code +998XXXXXXXXX}, from however Telegram wrote the number ("998901234558",
     * "+998 90 123 45 58"); empty for any other country.
     */
    public static Optional<String> normalise(String raw) {
        String digits = raw == null ? "" : raw.replaceAll("\\D", "");
        return digits.length() == 12 && digits.startsWith("998") ? Optional.of("+" + digits) : Optional.empty();
    }
}
