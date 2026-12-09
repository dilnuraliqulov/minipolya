package uz.minipolya.minipolya_backend.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R20: first name, last name and phone, set only by the player. */
@DatabaseTest
class UserProfileTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private UserRepository userRepository;

    private User player;
    private String token;

    @BeforeEach
    void setUp() {
        player = data.user("Telegram Name");
        player.setPhone(null);
        player.setPhoneVerifiedAt(null);
        userRepository.save(player);
        token = data.bearer(player);
    }

    private ResultActions patchMe(String json) throws Exception {
        return mvc.perform(patch("/api/users/me").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void aNewProfileHasNoFirstOrLastNameUntilThePlayerSetsThem() throws Exception {
        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.name").value("Telegram Name"))
                .andExpect(jsonPath("$.data.firstName").doesNotExist())
                .andExpect(jsonPath("$.data.lastName").doesNotExist())
                .andExpect(jsonPath("$.data.phone").doesNotExist());
    }

    @Test
    void settingTheNamesRewritesTheDisplayName() throws Exception {
        patchMe("{\"firstName\":\"  Jasur \",\"lastName\":\"Toshmatov\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstName").value("Jasur"))
                .andExpect(jsonPath("$.data.lastName").value("Toshmatov"))
                .andExpect(jsonPath("$.data.name").value("Jasur Toshmatov"))
                .andExpect(jsonPath("$.data.phoneVerified").value(false));

        // Only the last name: the display name follows, the first name stays.
        patchMe("{\"lastName\":\"Aliyev\"}")
                .andExpect(jsonPath("$.data.firstName").value("Jasur"))
                .andExpect(jsonPath("$.data.name").value("Jasur Aliyev"));
        assertThat(userRepository.findById(player.getId()).orElseThrow().getLastName()).isEqualTo("Aliyev");
    }

    @Test
    void choosingALanguageInTheAppIsRememberedAsTheUsersOwnChoice() throws Exception {
        patchMe("{\"firstName\":\"Jasur\"}").andExpect(status().isOk());
        assertThat(userRepository.findById(player.getId()).orElseThrow().getLanguageChosenAt()).isNull();

        // Even the language already saved counts once the user picks it.
        patchMe("{\"language\":\"uz\"}").andExpect(status().isOk());
        assertThat(userRepository.findById(player.getId()).orElseThrow().getLanguageChosenAt()).isNotNull();
    }

    @Test
    void theLastNameIsOptionalAndAnEmptyOneClearsIt() throws Exception {
        patchMe("{\"firstName\":\"Jasur\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Jasur"))
                .andExpect(jsonPath("$.data.lastName").doesNotExist());

        patchMe("{\"lastName\":\"Toshmatov\"}").andExpect(jsonPath("$.data.name").value("Jasur Toshmatov"));

        patchMe("{\"lastName\":\"  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lastName").doesNotExist())
                .andExpect(jsonPath("$.data.name").value("Jasur"));
        assertThat(userRepository.findById(player.getId()).orElseThrow().getLastName()).isNull();
    }

    @Test
    void invalidValuesAre400WithTheirOwnMessage() throws Exception {
        patchMe("{\"firstName\":\"   \"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("firstName must be between 1 and 60 characters"));
        patchMe("{\"lastName\":\"" + "x".repeat(61) + "\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("lastName must be between 1 and 60 characters"));
        for (String phone : new String[] {"998901234567", "+99890123456", "+7901234567", "+998 90 123 45 67"}) {
            patchMe("{\"phone\":\"" + phone + "\"}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("phone must be in the format +998XXXXXXXXX"));
        }
        // Nothing was written.
        User unchanged = userRepository.findById(player.getId()).orElseThrow();
        assertThat(unchanged.getFirstName()).isNull();
        assertThat(unchanged.getPhone()).isNull();
    }

    @Test
    void aPictureFromTheSetIsKeptAndAnEmptyOneGoesBackToTheTelegramPhoto() throws Exception {
        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.avatar").doesNotExist());

        patchMe("{\"avatar\":\"ball-fire\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatar").value("ball-fire"));
        assertThat(userRepository.findById(player.getId()).orElseThrow().getAvatar()).isEqualTo("ball-fire");

        // Another field alone leaves the picture as it is.
        patchMe("{\"firstName\":\"Jasur\"}").andExpect(jsonPath("$.data.avatar").value("ball-fire"));

        patchMe("{\"avatar\":\"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatar").doesNotExist());
        assertThat(userRepository.findById(player.getId()).orElseThrow().getAvatar()).isNull();
    }

    @Test
    void onlyThePicturesOfTheSetAreAccepted() throws Exception {
        for (String avatar : new String[] {"dragon", "BALL", " ball", "https://example.com/x.png", "../ball"}) {
            patchMe("{\"avatar\":\"" + avatar + "\"}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("avatar must be one of the Mini App's profile pictures"));
        }
        assertThat(userRepository.findById(player.getId()).orElseThrow().getAvatar()).isNull();
    }

    @Test
    void aTypedPhoneIsRefusedBecauseItCannotBeVerified() throws Exception {
        patchMe("{\"phone\":\"+998901234567\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PHONE_NOT_EDITABLE"));
        assertThat(userRepository.findById(player.getId()).orElseThrow().getPhone()).isNull();
    }

    @Test
    void sendingThePhoneAlreadySavedChangesNothing() throws Exception {
        player.setPhone("+998901111111");
        player.setPhoneVerifiedAt(java.time.OffsetDateTime.now());
        userRepository.save(player);

        patchMe("{\"phone\":\"+998901111111\",\"lastName\":\"Aliyev\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phoneVerified").value(true));
        patchMe("{\"phone\":\"+998902222222\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PHONE_NOT_EDITABLE"));
        assertThat(userRepository.findById(player.getId()).orElseThrow().getPhone()).isEqualTo("+998901111111");
    }

    @Test
    void meSaysWhetherThePhoneIsVerifiedAndMasksIt() throws Exception {
        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.phoneVerified").value(false))
                .andExpect(jsonPath("$.data.maskedPhone").doesNotExist());

        player.setPhone("+998911234543");
        player.setPhoneVerifiedAt(java.time.OffsetDateTime.now());
        userRepository.save(player);

        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.phoneVerified").value(true))
                .andExpect(jsonPath("$.data.maskedPhone").value("+998 91 *** ** 43"));
    }

    @Test
    void aPhoneSavedBeforeVerificationExistedIsNotVerifiedUntilShared() throws Exception {
        // Changeset 058 marks every phone saved before it as verified; a row without the date is not.
        player.setPhone("+998903334455");
        userRepository.save(player);

        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.phoneVerified").value(false))
                .andExpect(jsonPath("$.data.maskedPhone").value("+998 90 *** ** 55"));
    }
}
