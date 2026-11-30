package uz.minipolya.minipolya_backend.provider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** THE card rule: 16 digits with a prefix of 8600 / 5614 (Uzcard) or 9860 (Humo). */
class CardMaskTest {

    @ParameterizedTest
    @CsvSource({
            "8600123412341234, uzcard",
            "5614688715378807, uzcard",
            "9860123412341234, humo",
            "4111111111111111, unknown",
            "5555555555554444, unknown",
            "'', unknown",
    })
    void theFirstFourDigitsNameTheCardSystem(String pan, String type) {
        assertThat(CardMask.type(pan)).isEqualTo(type);
    }

    @Test
    void aProviderMaskedNumberKeepsItsType() {
        assertThat(CardMask.type("561468******8807")).isEqualTo("uzcard");
        assertThat(CardMask.pan("561468******8807")).isEqualTo("5614 •••• •••• 8807");
    }

    @Test
    void onlySixteenDigitsWithAKnownPrefixAreSupported() {
        assertThat(CardMask.isSupported("5614688715378807")).isTrue();
        assertThat(CardMask.isSupported("8600123412341234")).isTrue();
        assertThat(CardMask.isSupported("9860123412341234")).isTrue();
        assertThat(CardMask.isSupported("4111111111111111")).isFalse();
        assertThat(CardMask.isSupported("561468871537880")).isFalse();
        assertThat(CardMask.isSupported("56146887153788071")).isFalse();
        assertThat(CardMask.isSupported("5614 6887 1537 8807")).isFalse();
        assertThat(CardMask.isSupported(null)).isFalse();
    }
}
