package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uz.minipolya.minipolya_backend.config.JwtProvider;
import uz.minipolya.minipolya_backend.dto.response.AuthResponse;
import uz.minipolya.minipolya_backend.dto.response.BlockedAccountResponse;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.AccountBlockedException;
import uz.minipolya.minipolya_backend.mapper.UserMapper;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.util.TelegramAuthValidator;
import uz.minipolya.minipolya_backend.util.TelegramUserData;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final UUID USER_ID_1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID USER_ID_5 = UUID.fromString("00000000-0000-0000-0000-000000000005");

    @Mock
    private TelegramAuthValidator telegramAuthValidator;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserMapper userMapper;
    @Mock
    private JwtProvider jwtProvider;

    @Mock
    private AccountBlockService accountBlockService;
    @Mock
    private AuditService auditService;

    @InjectMocks
    private AuthService authService;

    @Test
    void createsUserWhenTelegramIdIsNew() {
        TelegramUserData data = new TelegramUserData(777L, "Ali", "Valiyev", "ali", "ru");
        when(telegramAuthValidator.validate("init")).thenReturn(data);
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.empty());

        User saved = User.builder().id(USER_ID_1).telegramId(777L).name("Ali Valiyev").language("ru").build();
        when(userRepository.save(any(User.class))).thenReturn(saved);
        when(jwtProvider.generateToken(saved)).thenReturn("jwt-token");
        UserResponse mapped = UserResponse.builder().id(USER_ID_1).telegramId(777L).name("Ali Valiyev").build();
        when(userMapper.toResponse(saved)).thenReturn(mapped);

        AuthResponse result = authService.authenticateTelegram("init");

        assertThat(result.getToken()).isEqualTo("jwt-token");
        assertThat(result.getUser()).isEqualTo(mapped);
        // Telegram says "ru"; a new user still starts in Uzbek.
        org.mockito.ArgumentCaptor<User> created = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(created.capture());
        assertThat(created.getValue().getLanguage()).isEqualTo("uz");
        assertThat(created.getValue().getName()).isEqualTo("Ali Valiyev");
        // The first name comes from Telegram; the last name stays the user's own to give.
        assertThat(created.getValue().getFirstName()).isEqualTo("Ali");
        assertThat(created.getValue().getLastName()).isNull();
    }

    @Test
    void anExistingUserWithoutAFirstNameGetsTelegramsOnceAudited() {
        when(telegramAuthValidator.validate("init")).thenReturn(new TelegramUserData(777L, "  Ali ", null, "ali", "uz"));
        User existing = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(existing));
        when(userRepository.save(existing)).thenReturn(existing);

        authService.authenticateTelegram("init");

        assertThat(existing.getFirstName()).isEqualTo("Ali");
        verify(userRepository).save(existing);
        verify(auditService).record(org.mockito.ArgumentMatchers.argThat(entry ->
                entry.getAction() == uz.minipolya.minipolya_backend.audit.AuditAction.PROFILE_UPDATED));
    }

    @Test
    void aFirstNameTheUserSetIsNeverOverwritten() {
        when(telegramAuthValidator.validate("init")).thenReturn(new TelegramUserData(777L, "Telegram", null, "t", "uz"));
        User existing = User.builder().id(USER_ID_5).telegramId(777L).name("Mine").firstName("Mine").build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(existing));

        authService.authenticateTelegram("init");

        assertThat(existing.getFirstName()).isEqualTo("Mine");
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void aTelegramFirstNameIsTrimmedAndCutToSixtyAndABlankOneIsNone() {
        assertThat(AuthService.telegramFirstName(new TelegramUserData(1L, "x".repeat(70), null, null, null)))
                .hasSize(60);
        assertThat(AuthService.telegramFirstName(new TelegramUserData(1L, "   ", null, "u", null))).isNull();
        assertThat(AuthService.telegramFirstName(new TelegramUserData(1L, null, null, "u", null))).isNull();
    }

    @Test
    void aNewUserStartsInUzbekWhateverTheirTelegramLanguage() {
        for (String telegramLanguage : new String[] {"ru", "en", "uz", "de", null}) {
            org.mockito.Mockito.reset(userRepository);
            when(telegramAuthValidator.validate("init"))
                    .thenReturn(new TelegramUserData(778L, "Vali", null, "vali", telegramLanguage));
            when(userRepository.findByTelegramId(778L)).thenReturn(Optional.empty());
            when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

            authService.authenticateTelegram("init");

            org.mockito.ArgumentCaptor<User> created = org.mockito.ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(created.capture());
            assertThat(created.getValue().getLanguage()).as("Telegram %s", telegramLanguage).isEqualTo("uz");
        }
    }

    @Test
    void reusesExistingUserWithoutSaving() {
        TelegramUserData data = new TelegramUserData(777L, "Ali", null, "ali", "uz");
        when(telegramAuthValidator.validate("init")).thenReturn(data);
        User existing = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").firstName("Ali").build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(existing));
        when(jwtProvider.generateToken(existing)).thenReturn("jwt-token");
        when(userMapper.toResponse(existing)).thenReturn(UserResponse.builder().id(USER_ID_5).build());

        AuthResponse result = authService.authenticateTelegram("init");

        assertThat(result.getToken()).isEqualTo("jwt-token");
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void keepsTelegramsPhotoLinkWhenItChanges() {
        String photo = "https://t.me/i/userpic/320/abc.svg";
        when(telegramAuthValidator.validate("init"))
                .thenReturn(new TelegramUserData(777L, "Ali", null, "ali", "uz", photo));
        User existing = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").firstName("Ali").build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(existing));
        when(userRepository.save(existing)).thenReturn(existing);
        when(jwtProvider.generateToken(existing)).thenReturn("jwt-token");
        when(userMapper.toResponse(existing)).thenReturn(UserResponse.builder().id(USER_ID_5).build());

        authService.authenticateTelegram("init");

        assertThat(existing.getPhotoUrl()).isEqualTo(photo);
        verify(userRepository).save(existing);
        verify(auditService, never()).record(any());
    }

    @Test
    void aSignInWithoutAPhotoKeepsTheSavedOneAndSavesNothing() {
        String saved = "https://t.me/i/userpic/320/old.svg";
        when(telegramAuthValidator.validate("init")).thenReturn(new TelegramUserData(777L, "Ali", null, "ali", "uz"));
        User existing = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").firstName("Ali").photoUrl(saved).build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(existing));
        when(jwtProvider.generateToken(existing)).thenReturn("jwt-token");
        when(userMapper.toResponse(existing)).thenReturn(UserResponse.builder().id(USER_ID_5).build());

        authService.authenticateTelegram("init");

        assertThat(existing.getPhotoUrl()).isEqualTo(saved);
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void keepsOnlyHttpsPhotoLinksOnTelegramsOwnHost() {
        assertThat(AuthService.safePhotoUrl("https://t.me/i/userpic/320/abc.jpg")).isEqualTo("https://t.me/i/userpic/320/abc.jpg");
        assertThat(AuthService.safePhotoUrl(null)).isNull();
        assertThat(AuthService.safePhotoUrl("  ")).isNull();
        assertThat(AuthService.safePhotoUrl("http://t.me/i/userpic/320/abc.jpg")).isNull();
        assertThat(AuthService.safePhotoUrl("https://evil.example/i/userpic/320/abc.jpg")).isNull();
        assertThat(AuthService.safePhotoUrl("https://t.me.evil.example/abc.jpg")).isNull();
        assertThat(AuthService.safePhotoUrl("https://user@t.me/abc.jpg")).isNull();
        assertThat(AuthService.safePhotoUrl("https://t.me:8443/abc.jpg")).isNull();
        assertThat(AuthService.safePhotoUrl("javascript:alert(1)")).isNull();
        assertThat(AuthService.safePhotoUrl("data:image/svg+xml,<svg/>")).isNull();
        assertThat(AuthService.safePhotoUrl("https://t.me/" + "a".repeat(600))).isNull();
    }

    @Test
    void blockedUserCannotSignIn() {
        TelegramUserData data = new TelegramUserData(777L, "Ali", null, "ali", "uz");
        when(telegramAuthValidator.validate("init")).thenReturn(data);
        User blocked = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").firstName("Ali").isBlocked(true).build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(blocked));
        BlockedAccountResponse why = BlockedAccountResponse.builder().reason("Spam").build();
        when(accountBlockService.details(USER_ID_5)).thenReturn(why);

        assertThatThrownBy(() -> authService.authenticateTelegram("init"))
                .isInstanceOf(AccountBlockedException.class)
                .hasMessage("Account is blocked")
                .satisfies(ex -> {
                    assertThat(((AccountBlockedException) ex).getCode()).isEqualTo("ACCOUNT_BLOCKED");
                    assertThat(((AccountBlockedException) ex).getData()).isSameAs(why);
                });

        verify(jwtProvider, never()).generateToken(any(User.class));
    }

    @Test
    void unblockedUserCanSignInAgain() {
        TelegramUserData data = new TelegramUserData(777L, "Ali", null, "ali", "uz");
        when(telegramAuthValidator.validate("init")).thenReturn(data);
        User user = User.builder().id(USER_ID_5).telegramId(777L).name("Ali").firstName("Ali").isBlocked(false).build();
        when(userRepository.findByTelegramId(777L)).thenReturn(Optional.of(user));
        when(jwtProvider.generateToken(user)).thenReturn("jwt-token");
        when(userMapper.toResponse(user)).thenReturn(UserResponse.builder().id(USER_ID_5).build());

        assertThat(authService.authenticateTelegram("init").getToken()).isEqualTo("jwt-token");
    }
}
