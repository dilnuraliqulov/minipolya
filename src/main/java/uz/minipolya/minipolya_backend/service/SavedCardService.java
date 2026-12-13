package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.dto.request.AddCardRequest;
import uz.minipolya.minipolya_backend.dto.request.ConfirmCardRequest;
import uz.minipolya.minipolya_backend.dto.request.ResendCardCodeRequest;
import uz.minipolya.minipolya_backend.dto.response.CardBindingResponse;
import uz.minipolya.minipolya_backend.dto.response.SavedCardResponse;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails;
import uz.minipolya.minipolya_backend.entity.SavedCard;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.CardBindingException;
import uz.minipolya.minipolya_backend.exception.CardPaymentsDisabledException;
import uz.minipolya.minipolya_backend.exception.OwnerNotReadyException;
import uz.minipolya.minipolya_backend.exception.ForbiddenException;
import uz.minipolya.minipolya_backend.exception.ProviderUnavailableException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.SavedCardMapper;
import uz.minipolya.minipolya_backend.provider.AtmosCodes;
import uz.minipolya.minipolya_backend.provider.BoundCard;
import uz.minipolya.minipolya_backend.provider.CardMask;
import uz.minipolya.minipolya_backend.provider.CardBindingStart;
import uz.minipolya.minipolya_backend.provider.PaymentProviderException;
import uz.minipolya.minipolya_backend.provider.PaymentProvider;
import uz.minipolya.minipolya_backend.provider.ProviderTimeoutException;
import uz.minipolya.minipolya_backend.repository.OwnerLegalDetailsRepository;
import uz.minipolya.minipolya_backend.repository.SavedCardRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;

import java.util.List;
import java.util.UUID;

/**
 * A player's saved cards. Binding is two steps: {@link #addCard} hands the card
 * number straight to the provider and gets back a binding id, then
 * {@link #confirmCard} exchanges that id plus the SMS code for a token and a
 * masked number — the only two things we store.
 *
 * <p>The card number never reaches this service's own state, the database or the
 * log. Deleting a card deactivates it so past payments remain explainable.
 *
 * <p>It is also the gate in front of every <em>new</em> card payment
 * ({@link #requireNewCardPayment}): the card-payment kill switch
 * ({@code platform_settings.card_payments_enabled}) and the stadium owner's readiness to be
 * paid. Every service that starts card money already resolves the card here, so each calls
 * the gate first — before a row is written or the provider is called. Payments already under
 * way (captures of existing holds, refunds, reversals, the reconcile job) never pass through it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SavedCardService {

    private final SavedCardRepository savedCardRepository;
    private final UserRepository userRepository;
    private final PaymentProvider paymentProvider;
    private final SavedCardMapper savedCardMapper;
    private final PlatformSettingsService platformSettingsService;
    private final OwnerLegalDetailsRepository ownerLegalDetailsRepository;

    /**
     * 409 {@code CARD_PAYMENTS_DISABLED} while the kill switch is off. Called before any row
     * is written and before any provider call — card binding included.
     *
     * @param language the user's saved language, for the message (anything else means uz)
     */
    @Transactional(readOnly = true)
    public void requireCardPaymentsEnabled(String language) {
        if (!platformSettingsService.cardPaymentsEnabled()) {
            log.info("Card payment refused: card payments are switched off");
            throw new CardPaymentsDisabledException(language);
        }
    }

    /**
     * The gate in front of a new card payment on this stadium: the kill switch first
     * ({@link #requireCardPaymentsEnabled}), then the owner's readiness — 409
     * {@code OWNER_NOT_READY} when the owner cannot receive payouts
     * ({@link OwnerLegalDetails#canReceivePayouts}: legal form, a valid tax id, a signed
     * contract and its recipient id). Without it ATMOS would refuse the owner's split and the
     * player would see a 502.
     */
    @Transactional(readOnly = true)
    public void requireNewCardPayment(Stadium stadium, String language) {
        requireCardPaymentsEnabled(language);
        User owner = stadium == null ? null : stadium.getOwner();
        boolean ready = owner != null && ownerLegalDetailsRepository.findById(owner.getId())
                .map(OwnerLegalDetails::canReceivePayouts)
                .orElse(false);
        if (!ready) {
            log.info("Card payment refused: the owner of stadium {} cannot receive payouts",
                    stadium == null ? null : stadium.getId());
            throw new OwnerNotReadyException(language);
        }
    }

    /**
     * Step one: ask the provider to start a binding. Nothing is persisted —
     * an abandoned binding simply expires at the provider.
     */
    @Transactional(readOnly = true)
    public CardBindingResponse addCard(UUID userId, AddCardRequest request) {
        User user = requireUser(userId);
        requireCardPaymentsEnabled(user.getLanguage());
        // Before the provider is asked: a card system we do not take is refused here.
        if (!CardMask.isSupported(digits(request.getCardNumber()))) {
            log.info("Card binding refused before the provider: userId={} unsupported card type", userId);
            throw new CardBindingException(CARD_NOT_SUPPORTED, CARD_NOT_SUPPORTED_MESSAGE);
        }
        requireNotSavedAlready(userId, request.getCardNumber(), request.getExpiry());
        CardBindingStart binding = binding(() -> {
            try {
                return paymentProvider.bindCardInit(request.getCardNumber(), request.getExpiry());
            } catch (PaymentProviderException ex) {
                // ATMOS answers bind-card/init with STPIMS-ERR-001 ("internal error") for a card
                // it has already bound — seen on the sandbox when a card was added again. Here,
                // and only here, that means "you have this card", not "the service is down".
                if (BIND_INIT_DUPLICATE.equals(ex.getCode())) {
                    log.info("Card binding refused by the provider as a card bound before: userId={}", userId);
                    throw CardBindingException.alreadyAdded();
                }
                throw ex;
            }
        });
        log.info("Card binding started for userId={} bindingId={}", userId, binding.bindingId());
        return toResponse(binding);
    }

    /** Sends the SMS code again, once the provider's cooldown has passed. */
    @Transactional(readOnly = true)
    public CardBindingResponse resendCode(UUID userId, ResendCardCodeRequest request) {
        User user = requireUser(userId);
        requireCardPaymentsEnabled(user.getLanguage());
        CardBindingStart binding = binding(() -> paymentProvider.resendBindingCode(request.getBindingId()));
        log.info("Card binding code sent again for userId={} bindingId={}", userId, binding.bindingId());
        return toResponse(binding);
    }

    /** Step two: confirm with the SMS code and keep the token plus masked number. */
    @Transactional
    public SavedCardResponse confirmCard(UUID userId, ConfirmCardRequest request) {
        User user = requireUser(userId);
        requireCardPaymentsEnabled(user.getLanguage());
        BoundCard bound = binding(() -> paymentProvider.bindCardConfirm(request.getBindingId(), request.getSmsCode()));

        SavedCard saved = savedCardRepository.save(SavedCard.builder()
                .user(user)
                .providerToken(bound.cardToken())
                .providerCardId(bound.cardId())
                .maskedNumber(bound.maskedPan())
                .expiry(bound.expiry())
                .cardType(cardTypeOf(bound.maskedPan()))
                .isActive(true)
                .build());

        log.info("Card saved: id={} userId={} masked={} type={}",
                saved.getId(), userId, saved.getMaskedNumber(), saved.getCardType());
        return savedCardMapper.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<SavedCardResponse> getMyCards(UUID userId) {
        return savedCardRepository.findByUserIdAndIsActiveTrue(userId).stream()
                .map(savedCardMapper::toResponse)
                .toList();
    }

    /** Soft delete: the row stays so historical payments still make sense. */
    @Transactional
    public void deleteCard(UUID userId, UUID cardId) {
        SavedCard card = savedCardRepository.findById(cardId)
                .orElseThrow(() -> new ResourceNotFoundException("Card not found"));
        if (card.getUser() == null || !card.getUser().getId().equals(userId)) {
            throw new ForbiddenException("This card does not belong to you");
        }
        if (card.getProviderCardId() != null) {
            try {
                paymentProvider.removeCard(card.getProviderCardId(), card.getProviderToken());
            } catch (PaymentProviderException ex) {
                // The player asked for the card to be gone; it is unusable here either way.
                log.warn("Provider could not remove card {}: code={}", cardId, ex.getCode());
            }
        }
        card.setActive(false);
        savedCardRepository.save(card);
        log.info("Card deleted: id={} userId={}", cardId, userId);
    }

    /** uzcard (8600…, 5614…), humo (9860…), or unknown — from the masked number's first digits. */
    static String cardTypeOf(String maskedPan) {
        return CardMask.type(maskedPan);
    }

    private static CardBindingResponse toResponse(CardBindingStart binding) {
        return CardBindingResponse.builder()
                .bindingId(binding.bindingId())
                .maskedPhone(binding.maskedPhone())
                .build();
    }

    /**
     * Runs one binding call and turns the provider's refusal into an answer the player can
     * act on ({@link CardBindingException}, 400 with a code). An unreachable provider is 502:
     * nothing was bound, the player may simply try again. The provider's own code is
     * logged, never shown.
     */
    private static <T> T binding(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (ProviderTimeoutException ex) {
            log.warn("Card binding call unanswered: {}", ex.getMessage());
            throw new ProviderUnavailableException(PROVIDER_UNAVAILABLE);
        } catch (PaymentProviderException ex) {
            log.info("Card binding refused by the provider: code={}", ex.getCode());
            if (AtmosCodes.isUnavailable(ex.getCode())) {
                throw new ProviderUnavailableException(PROVIDER_UNAVAILABLE);
            }
            throw bindingError(ex.getCode());
        }
    }

    static final String PROVIDER_UNAVAILABLE =
            "To'lov tizimi vaqtincha ishlamayapti. Birozdan so'ng qayta urinib ko'ring";

    static final String CARD_NOT_SUPPORTED = "CARD_NOT_SUPPORTED";
    static final String CARD_NOT_SUPPORTED_MESSAGE = "Bu turdagi karta qoʻllab-quvvatlanmaydi";

    /** What ATMOS answers bind-card/init with for a card that is already bound. */
    static final String BIND_INIT_DUPLICATE = "STPIMS-ERR-001";

    /**
     * 409 when the player already has this card: the same masked number (first and last four
     * digits) and the same expiry among their active cards. Checked before ATMOS is asked,
     * because ATMOS refuses a card it has bound before with a bare internal error.
     */
    private void requireNotSavedAlready(UUID userId, String cardNumber, String expiry) {
        String masked = CardMask.pan(cardNumber);
        String expiryDigits = digits(expiry);
        boolean saved = savedCardRepository.findByUserIdAndIsActiveTrue(userId).stream()
                .anyMatch(card -> masked.equals(card.getMaskedNumber()) && expiryDigits.equals(digits(card.getExpiry())));
        if (saved) {
            log.info("Card binding refused before the provider: userId={} already has {}", userId, masked);
            throw CardBindingException.alreadyAdded();
        }
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("[^0-9]", "");
    }

    static CardBindingException bindingError(String providerCode) {
        return switch (providerCode == null ? "" : providerCode) {
            case AtmosCodes.WRONG_CARD_NUMBER, "STPIMS-ERR-050" -> new CardBindingException(
                    CARD_NOT_SUPPORTED, CARD_NOT_SUPPORTED_MESSAGE);
            case AtmosCodes.WRONG_EXPIRY, AtmosCodes.CARD_NOT_FOUND -> new CardBindingException(
                    "CARD_EXPIRY_INVALID", "Karta raqami yoki amal qilish muddati noto'g'ri");
            case AtmosCodes.CARD_EXPIRED -> new CardBindingException(
                    "CARD_EXPIRED", "Kartaning amal qilish muddati tugagan");
            case AtmosCodes.WRONG_OTP -> new CardBindingException(
                    "SMS_CODE_WRONG", "SMS kod noto'g'ri");
            case AtmosCodes.OTP_EXPIRED -> new CardBindingException(
                    "SMS_CODE_EXPIRED", "SMS kodning muddati tugagan. Kodni qayta yuboring");
            case AtmosCodes.OTP_RESEND_TOO_EARLY -> new CardBindingException(
                    "SMS_RESEND_TOO_EARLY", "Kodni qayta yuborish uchun biroz kuting");
            case AtmosCodes.RESEND_UNSUPPORTED -> new CardBindingException(
                    "SMS_RESEND_UNAVAILABLE", "Kodni qayta olish uchun karta ma'lumotlarini qaytadan kiriting");
            case AtmosCodes.BINDING_NOT_FOUND -> new CardBindingException(
                    "BINDING_NOT_FOUND", "Karta qo'shish jarayoni topilmadi. Qaytadan boshlang");
            default -> new CardBindingException(
                    "CARD_BINDING_FAILED", "Kartani qo'shib bo'lmadi. Boshqa karta bilan urinib ko'ring");
        };
    }

    /**
     * An active card belonging to this user, for the payment flows. Kept here so
     * the ownership check lives in one place.
     */
    @Transactional(readOnly = true)
    public SavedCard requireOwnedCard(UUID userId, UUID cardId) {
        return savedCardRepository.findByIdAndUserIdAndIsActiveTrue(cardId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Card not found"));
    }

    private User requireUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
