package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.dto.request.AddCardRequest;
import uz.minipolya.minipolya_backend.dto.request.ConfirmCardRequest;
import uz.minipolya.minipolya_backend.dto.request.ResendCardCodeRequest;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.CardPaymentsDisabledException;
import uz.minipolya.minipolya_backend.exception.OwnerNotReadyException;
import uz.minipolya.minipolya_backend.mapper.SavedCardMapperImpl;
import uz.minipolya.minipolya_backend.provider.PaymentProvider;
import uz.minipolya.minipolya_backend.repository.OwnerLegalDetailsRepository;
import uz.minipolya.minipolya_backend.repository.SavedCardRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The gate in front of every new card payment ({@link SavedCardService#requireNewCardPayment}):
 * the kill switch first, then the owner's readiness. Card binding answers to the switch alone.
 * Refused before the provider is asked anything.
 */
class CardPaymentGateTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID OWNER_ID = UUID.randomUUID();

    private PlatformSettingsService settings;
    private OwnerLegalDetailsRepository legalDetails;
    private PaymentProvider provider;
    private SavedCardService service;
    private Stadium stadium;

    @BeforeEach
    void setUp() {
        settings = mock(PlatformSettingsService.class);
        legalDetails = mock(OwnerLegalDetailsRepository.class);
        provider = mock(PaymentProvider.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(USER_ID)).thenReturn(Optional.of(User.builder().id(USER_ID).language("en").build()));
        service = new SavedCardService(mock(SavedCardRepository.class), users, provider, new SavedCardMapperImpl(),
                settings, legalDetails);
        stadium = Stadium.builder().id(UUID.randomUUID()).owner(User.builder().id(OWNER_ID).build()).build();
    }

    private void ownerHas(OwnerLegalDetails details) {
        when(legalDetails.findById(OWNER_ID)).thenReturn(Optional.ofNullable(details));
    }

    private static OwnerLegalDetails ready() {
        return OwnerLegalDetails.builder().userId(OWNER_ID).legalType(OwnerLegalDetails.LegalType.YATT)
                .tin("123456789").atmosContractStatus(OwnerLegalDetails.ContractStatus.SIGNED)
                .atmosRecipientId("11299").build();
    }

    @Test
    void switchedOnWithAReadyOwnerPasses() {
        when(settings.cardPaymentsEnabled()).thenReturn(true);
        ownerHas(ready());

        assertThatCode(() -> service.requireNewCardPayment(stadium, "uz")).doesNotThrowAnyException();
    }

    @Test
    void switchedOffIsRefusedBeforeTheOwnerIsEvenLookedAt() {
        when(settings.cardPaymentsEnabled()).thenReturn(false);

        assertThatThrownBy(() -> service.requireNewCardPayment(stadium, "en"))
                .isInstanceOf(CardPaymentsDisabledException.class)
                .hasMessage("Card payments are switched off for now. Please try again later");
        verifyNoInteractions(legalDetails);
    }

    @Test
    void aRevokedContractIsOwnerNotReady() {
        when(settings.cardPaymentsEnabled()).thenReturn(true);
        OwnerLegalDetails revoked = ready();
        revoked.setAtmosContractStatus(OwnerLegalDetails.ContractStatus.PENDING);
        ownerHas(revoked);

        assertThatThrownBy(() -> service.requireNewCardPayment(stadium, "uz"))
                .isInstanceOf(OwnerNotReadyException.class);
    }

    @Test
    void aMissingTaxIdIsOwnerNotReady() {
        when(settings.cardPaymentsEnabled()).thenReturn(true);
        OwnerLegalDetails noTin = ready();
        noTin.setTin(null);
        ownerHas(noTin);

        assertThatThrownBy(() -> service.requireNewCardPayment(stadium, "uz"))
                .isInstanceOf(OwnerNotReadyException.class);
    }

    @Test
    void noLegalDetailsAtAllIsOwnerNotReady() {
        when(settings.cardPaymentsEnabled()).thenReturn(true);
        ownerHas(null);

        assertThatThrownBy(() -> service.requireNewCardPayment(stadium, "uz"))
                .isInstanceOf(OwnerNotReadyException.class);
    }

    @Test
    void cardBindingIsRefusedWhileSwitchedOffWithoutAskingTheProvider() {
        when(settings.cardPaymentsEnabled()).thenReturn(false);

        assertThatThrownBy(() -> service.addCard(USER_ID,
                AddCardRequest.builder().cardNumber("8600123412341234").expiry("12/29").build()))
                .isInstanceOf(CardPaymentsDisabledException.class);
        assertThatThrownBy(() -> service.resendCode(USER_ID,
                ResendCardCodeRequest.builder().bindingId("b-1").build()))
                .isInstanceOf(CardPaymentsDisabledException.class);
        assertThatThrownBy(() -> service.confirmCard(USER_ID,
                ConfirmCardRequest.builder().bindingId("b-1").smsCode("482913").build()))
                .isInstanceOf(CardPaymentsDisabledException.class);
        verify(provider, never()).bindCardInit(any(), any());
        verifyNoInteractions(provider);
    }
}
