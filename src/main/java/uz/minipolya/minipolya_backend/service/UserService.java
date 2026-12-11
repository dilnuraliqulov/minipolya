package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.dto.request.UpdateUserRequest;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.PhoneNotEditableException;
import uz.minipolya.minipolya_backend.exception.PhoneTakenException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.UserMapper;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.util.ProfileAvatars;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Profile read/update for the authenticated user. First name and last name are set only by
 * the user themselves; Telegram never fills them in. The phone is the opposite: only the
 * user's own Telegram contact sets it ({@link #saveVerifiedPhone}), never a typed number.
 */
@Service
@RequiredArgsConstructor
public class UserService {

    private static final int NAME_PART_MAX = 60;
    private static final Pattern PHONE = Pattern.compile("^\\+998\\d{9}$");

    private final UserRepository userRepository;
    private final UserMapper userMapper;
    private final AuditService auditService;
    private final Clock clock;

    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(UUID userId) {
        return userMapper.toResponse(findOrThrow(userId));
    }

    /**
     * Applies the non-null fields. Setting {@code firstName} or {@code lastName} also rewrites
     * {@code name} as "first last", so every screen that shows the name keeps working.
     *
     * <p>The phone is not editable here: a typed number cannot be verified. Sending the phone
     * the user already has is accepted and changes nothing; any other is 400
     * {@code PHONE_NOT_EDITABLE}. A phone arrives only through {@link #saveVerifiedPhone}.
     */
    @Transactional
    public UserResponse updateProfile(UUID userId, UpdateUserRequest request) {
        String firstName = namePart("firstName", request.getFirstName());
        // The last name is optional: an empty one clears it.
        boolean clearLastName = request.getLastName() != null && request.getLastName().isBlank();
        String lastName = clearLastName ? null : namePart("lastName", request.getLastName());
        String phone = phone(request.getPhone());
        String avatar = avatar(request.getAvatar());

        User user = findOrThrow(userId);
        if (phone != null && !phone.equals(user.getPhone())) {
            throw new PhoneNotEditableException();
        }
        String nameBefore = user.getName();
        String firstBefore = user.getFirstName();
        String lastBefore = user.getLastName();
        String languageBefore = user.getLanguage();
        String avatarBefore = user.getAvatar();

        userMapper.updateUserFromRequest(request, user);
        if (request.getLanguage() != null) {
            // An explicit choice, even of the language already saved: from now on the bot's
            // /start speaks it rather than the Telegram app's language.
            user.setLanguageChosenAt(OffsetDateTime.now(clock));
        }
        if (avatar != null) {
            // "" clears the pick: the Telegram photo (or the initials) shows again.
            user.setAvatar(avatar.isEmpty() ? null : avatar);
        }
        if (firstName != null) {
            user.setFirstName(firstName);
        }
        if (lastName != null || clearLastName) {
            user.setLastName(lastName);
        }
        if ((firstName != null || lastName != null || clearLastName)
                && fullName(user.getFirstName(), user.getLastName()) != null) {
            user.setName(fullName(user.getFirstName(), user.getLastName()));
        }

        User saved = userRepository.saveAndFlush(user);

        AuditEntry audit = AuditEntry.player(userId, AuditAction.PROFILE_UPDATED)
                .entity(AuditEntityType.USER, userId, AuditLabels.user(saved))
                .change("firstName", firstBefore, saved.getFirstName())
                .change("lastName", lastBefore, saved.getLastName())
                .change("name", nameBefore, saved.getName())
                .change("language", languageBefore, saved.getLanguage())
                .change("avatar", avatarBefore, saved.getAvatar());
        if (!audit.getChanges().isEmpty()) {
            auditService.record(audit);
        }
        return userMapper.toResponse(saved);
    }

    /** Where a verified phone came from: the bot chat, or the Mini App's requestContact. */
    public enum PhoneSource {
        BOT(AuditAction.PHONE_SHARED_VIA_BOT),
        MINI_APP(AuditAction.PHONE_SHARED_IN_MINIAPP);

        private final AuditAction action;

        PhoneSource(AuditAction action) {
            this.action = action;
        }
    }

    /**
     * Saves the user's own Telegram contact, already checked to be theirs and normalised to
     * {@code +998XXXXXXXXX}, and marks it verified now. A new contact replaces the old phone
     * ("Raqamni yangilash"). Another account's phone is never overwritten or merged: 409
     * {@code PHONE_IN_USE}. Sharing the phone already saved and verified changes nothing.
     * Audited by source, never with the number.
     *
     * @return true when the phone or its verification changed
     */
    @Transactional
    public boolean saveVerifiedPhone(UUID userId, String phone, PhoneSource source) {
        if (phone == null || !PHONE.matcher(phone).matches()) {
            throw new BadRequestException("phone must be in the format +998XXXXXXXXX");
        }
        User user = findOrThrow(userId);
        if (phone.equals(user.getPhone()) && user.getPhoneVerifiedAt() != null) {
            return false;
        }
        userRepository.findByPhone(phone)
                .filter(other -> !other.getId().equals(userId))
                .ifPresent(other -> {
                    throw new PhoneTakenException();
                });
        boolean replaced = user.getPhone() != null && !phone.equals(user.getPhone());
        user.setPhone(phone);
        user.setPhoneVerifiedAt(OffsetDateTime.now(clock));
        User saved;
        try {
            saved = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            // Another account took the phone between the check and the write.
            throw new PhoneTakenException();
        }
        AuditEntry audit = AuditEntry.player(userId, source.action)
                .entity(AuditEntityType.USER, userId, AuditLabels.user(saved))
                .change("phoneChanged", false, true);
        if (replaced) {
            audit.change("phoneReplaced", false, true);
        }
        auditService.record(audit);
        return true;
    }

    /** "first last", or whichever of the two is set. */
    private static String fullName(String first, String last) {
        if (first == null) {
            return last;
        }
        return last == null ? first : first + " " + last;
    }

    private static String namePart(String field, String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > NAME_PART_MAX) {
            throw new BadRequestException(field + " must be between 1 and " + NAME_PART_MAX + " characters");
        }
        return trimmed;
    }

    /** null = unchanged, "" = clear, otherwise one of {@link ProfileAvatars#IDS}. */
    private static String avatar(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (!ProfileAvatars.isKnown(value)) {
            throw new BadRequestException("avatar must be one of the Mini App's profile pictures");
        }
        return value;
    }

    private static String phone(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (!PHONE.matcher(trimmed).matches()) {
            throw new BadRequestException("phone must be in the format +998XXXXXXXXX");
        }
        return trimmed;
    }

    private User findOrThrow(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
