package uz.minipolya.minipolya_backend.util;

/**
 * User fields extracted from a verified Telegram {@code initData} payload.
 * Only {@code telegramId} is guaranteed; the rest may be null. {@code photoUrl} is the raw
 * {@code photo_url} — AuthService keeps it only when it is an https://t.me/ link.
 */
public record TelegramUserData(
        Long telegramId,
        String firstName,
        String lastName,
        String username,
        String languageCode,
        String photoUrl
) {

    /** Without a photo: the bot's updates and tests, where Telegram sends none. */
    public TelegramUserData(Long telegramId, String firstName, String lastName, String username, String languageCode) {
        this(telegramId, firstName, lastName, username, languageCode, null);
    }

    /** Display name composed from first + last name, falling back to the username. */
    public String displayName() {
        StringBuilder sb = new StringBuilder();
        if (firstName != null && !firstName.isBlank()) {
            sb.append(firstName.trim());
        }
        if (lastName != null && !lastName.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(lastName.trim());
        }
        if (sb.isEmpty() && username != null && !username.isBlank()) {
            sb.append(username.trim());
        }
        return sb.isEmpty() ? "Player" : sb.toString();
    }
}
