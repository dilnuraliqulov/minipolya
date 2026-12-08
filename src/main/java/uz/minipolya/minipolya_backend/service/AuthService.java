package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.config.JwtProvider;
import uz.minipolya.minipolya_backend.dto.response.AuthResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.AccountBlockedException;
import uz.minipolya.minipolya_backend.mapper.UserMapper;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.util.TelegramAuthValidator;
import uz.minipolya.minipolya_backend.util.TelegramUserData;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Authentication flows. Currently: Telegram Mini App {@code initData} →
 * find-or-create user → signed JWT.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    /** Every new user starts in Uzbek, whatever Telegram's language is; they change it themselves. */
    static final String DEFAULT_LANGUAGE = "uz";
    private static final int FIRST_NAME_MAX = 60;
    private static final int PHOTO_URL_MAX = 512;

    private final TelegramAuthValidator telegramAuthValidator;
    private final UserRepository userRepository;
    private final UserMapper userMapper;
    private final JwtProvider jwtProvider;
    private final AccountBlockService accountBlockService;
    private final AuditService auditService;

    @Transactional
    public AuthResponse authenticateTelegram(String initData) {
        TelegramUserData data = telegramAuthValidator.validate(initData);

        User user = findOrCreateFromTelegram(data);

        AuthResponse response = signIn(user);
        log.info("Telegram auth succeeded for userId={} telegramId={}", user.getId(), user.getTelegramId());
        return response;
    }

    /**
     * The token and user for a sign-in — the Telegram one and the dev-only one alike. A
     * blocked user is refused with 403 ACCOUNT_BLOCKED and why and when.
     */
    public AuthResponse signIn(User user) {
        if (user.isBlocked()) {
            log.warn("Blocked user attempted to sign in: userId={} telegramId={}", user.getId(), user.getTelegramId());
            throw new AccountBlockedException(accountBlockService.details(user.getId()));
        }
        return AuthResponse.builder()
                .token(jwtProvider.generateToken(user))
                .user(userMapper.toResponse(user))
                .build();
    }

    /**
     * The user with this Telegram id, created on first sight (name from Telegram, language
     * uz). The only place a Telegram user is created: the Mini App sign-in and the bot's
     * /start both come here.
     */
    @Transactional
    public User findOrCreateFromTelegram(TelegramUserData data) {
        return userRepository.findByTelegramId(data.telegramId())
                .map(user -> keepPhoto(fillFirstName(user, data), data))
                .orElseGet(() -> createFromTelegram(data));
    }

    /**
     * Telegram's profile photo link, kept when it is a safe one and has changed. A sign-in
     * without one (the bot, or a launch where Telegram sends none) keeps the saved link.
     */
    private User keepPhoto(User user, TelegramUserData data) {
        String photo = safePhotoUrl(data.photoUrl());
        if (photo == null || photo.equals(user.getPhotoUrl())) {
            return user;
        }
        user.setPhotoUrl(photo);
        return userRepository.save(user);
    }

    /**
     * The photo link only when it is https on t.me itself, with no user info or port, and fits
     * the column; null for anything else. The Mini App shows it in an {@code <img>}, so nothing
     * but Telegram's own image host is ever stored.
     */
    static String safePhotoUrl(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > PHOTO_URL_MAX) {
            return null;
        }
        try {
            URI uri = new URI(raw.trim());
            boolean ok = "https".equals(uri.getScheme())
                    && "t.me".equals(uri.getHost())
                    && uri.getRawUserInfo() == null
                    && uri.getPort() == -1
                    && uri.getRawPath() != null && uri.getRawPath().startsWith("/");
            return ok ? uri.toString() : null;
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    /**
     * The first name, when the user has none yet, from Telegram's {@code first_name} — so a
     * user Telegram knows the name of never sees "Profilingizni toʻldiring". A first name the
     * user set is never overwritten; the last name is never taken (it is optional).
     */
    private User fillFirstName(User user, TelegramUserData data) {
        String first = telegramFirstName(data);
        if (first == null || (user.getFirstName() != null && !user.getFirstName().isBlank())) {
            return user;
        }
        user.setFirstName(first);
        User saved = userRepository.save(user);
        auditService.record(AuditEntry.player(saved.getId(), AuditAction.PROFILE_UPDATED)
                .entity(AuditEntityType.USER, saved.getId(), AuditLabels.user(saved))
                .change("firstName", null, first));
        return saved;
    }

    /** Telegram's first_name, trimmed and cut to the column's 60 characters; null when blank. */
    static String telegramFirstName(TelegramUserData data) {
        String first = data.firstName() == null ? "" : data.firstName().trim();
        if (first.isEmpty()) {
            return null;
        }
        return first.length() <= FIRST_NAME_MAX ? first : first.substring(0, FIRST_NAME_MAX).trim();
    }

    private User createFromTelegram(TelegramUserData data) {
        User user = User.builder()
                .telegramId(data.telegramId())
                .name(data.displayName())
                .firstName(telegramFirstName(data))
                .photoUrl(safePhotoUrl(data.photoUrl()))
                .language(DEFAULT_LANGUAGE)
                .build();
        User saved = userRepository.save(user);
        log.info("Created new user from Telegram: userId={} telegramId={}", saved.getId(), saved.getTelegramId());
        return saved;
    }
}
