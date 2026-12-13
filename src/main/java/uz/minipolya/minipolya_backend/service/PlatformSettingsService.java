package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.dto.request.UpdatePlatformSettingsRequest;
import uz.minipolya.minipolya_backend.dto.response.PlatformSettingsResponse;
import uz.minipolya.minipolya_backend.dto.response.SettingsPreviewResponse;
import uz.minipolya.minipolya_backend.entity.PlatformSettings;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.mapper.PlatformSettingsMapper;
import uz.minipolya.minipolya_backend.repository.PlatformSettingsRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;
import uz.minipolya.minipolya_backend.util.Soum;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads and updates the single {@code platform_settings} row. Every money rule
 * that is not per-stadium lives here: the service fee S on an ordinary booking, the
 * per-team fee F on a team game, the per-player service fee on a casual game, the
 * card fee ATMOS takes of each split, the default minimum, and the card-payment kill
 * switch ({@code card_payments_enabled}). Admins only
 * ({@code /api/admin/**}); a change applies to new bookings and games only: every
 * existing one keeps the fee frozen on it.
 *
 * <p>An update validates every supplied field before writing any of them, so a
 * rejected value leaves the row untouched, and records one audit entry naming
 * each changed field with its old and new value.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformSettingsService {

    private final PlatformSettingsRepository repository;
    private final PlatformSettingsMapper mapper;
    private final AuditService auditService;
    private final StadiumRepository stadiumRepository;

    @Transactional(readOnly = true)
    public PlatformSettingsResponse get() {
        return mapper.toResponse(current());
    }

    /**
     * The live settings row. Seeded by changeset 021; recreated with the
     * defaults if it is ever missing, so no caller has to handle its absence.
     */
    @Transactional
    public PlatformSettings current() {
        return repository.findAll().stream()
                .findFirst()
                .orElseGet(() -> repository.save(PlatformSettings.builder().build()));
    }

    /** Whether new card payments may start now (the kill switch, changeset 066). */
    @Transactional(readOnly = true)
    public boolean cardPaymentsEnabled() {
        return repository.findAll().stream().findFirst()
                .map(PlatformSettings::isCardPaymentsEnabled)
                .orElse(false);
    }

    /**
     * Turns the card-payment kill switch on or off — the same audited update as every other
     * setting ({@code SETTINGS_CHANGED}, field {@code cardPaymentsEnabled}).
     */
    @Transactional
    public PlatformSettingsResponse setCardPaymentsEnabled(boolean enabled, UUID adminUserId) {
        return update(UpdatePlatformSettingsRequest.builder().cardPaymentsEnabled(enabled).build(), adminUserId);
    }

    @Transactional
    public PlatformSettingsResponse update(UpdatePlatformSettingsRequest request, UUID adminUserId) {
        validate(request);

        PlatformSettings settings = current();
        AuditEntry audit = AuditEntry.admin(adminUserId, AuditAction.SETTINGS_CHANGED);

        Long bookingFee = request.getBookingServiceFee();
        if (bookingFee != null && bookingFee != settings.getBookingServiceFee()) {
            audit.change("bookingServiceFee", settings.getBookingServiceFee(), bookingFee);
            settings.setBookingServiceFee(bookingFee);
        }

        Long teamFee = request.getTeamGamePlatformFee();
        if (teamFee != null && teamFee != settings.getTeamGamePlatformFee()) {
            audit.change("teamGamePlatformFee", settings.getTeamGamePlatformFee(), teamFee);
            settings.setTeamGamePlatformFee(teamFee);
        }

        Long casualFee = request.getCasualGameServiceFee();
        if (casualFee != null && casualFee != settings.getCasualGameServiceFee()) {
            audit.change("casualGameServiceFee", settings.getCasualGameServiceFee(), casualFee);
            settings.setCasualGameServiceFee(casualFee);
        }

        Integer cardFeeBps = request.getCardFeeBps();
        if (cardFeeBps != null && cardFeeBps != settings.getCardFeeBps()) {
            audit.change("cardFeeBps", settings.getCardFeeBps(), cardFeeBps);
            settings.setCardFeeBps(cardFeeBps);
        }

        Long defaultMinimum = request.getDefaultMinBookingAmount();
        if (defaultMinimum != null && defaultMinimum != settings.getDefaultMinBookingAmount()) {
            audit.change("defaultMinBookingAmount", settings.getDefaultMinBookingAmount(), defaultMinimum);
            settings.setDefaultMinBookingAmount(defaultMinimum);
        }

        Boolean cardPayments = request.getCardPaymentsEnabled();
        if (cardPayments != null && cardPayments != settings.isCardPaymentsEnabled()) {
            audit.change("cardPaymentsEnabled", settings.isCardPaymentsEnabled(), cardPayments);
            settings.setCardPaymentsEnabled(cardPayments);
        }

        if (audit.getChanges().isEmpty()) {
            return mapper.toResponse(settings);
        }

        PlatformSettings saved = repository.save(settings);
        auditService.record(audit.entity(AuditEntityType.PLATFORM_SETTINGS, saved.getId(), "Platform settings"));
        log.info("Platform settings updated by admin {}: {}", adminUserId, audit.getChanges());
        return mapper.toResponse(saved);
    }

    /** The example pitch price of a preview: 200 000 so'm. */
    static final long EXAMPLE_PITCH_PRICE = 20_000_000L;

    /**
     * What a change would do, with the values the row would have afterwards; nothing is
     * written. Lists the stadiums whose minimum (own or default) is above a fee now but would
     * not be above the new one: their minimum option is hidden until it is raised.
     */
    @Transactional(readOnly = true)
    public SettingsPreviewResponse preview(UpdatePlatformSettingsRequest request) {
        validate(request);
        PlatformSettings now = current();
        long oldBooking = now.getBookingServiceFee();
        long oldTeam = now.getTeamGamePlatformFee();
        long oldDefault = now.getDefaultMinBookingAmount();
        long booking = request.getBookingServiceFee() != null ? request.getBookingServiceFee() : oldBooking;
        long team = request.getTeamGamePlatformFee() != null ? request.getTeamGamePlatformFee() : oldTeam;
        long defaultMinimum = request.getDefaultMinBookingAmount() != null
                ? request.getDefaultMinBookingAmount() : oldDefault;

        List<SettingsPreviewResponse.AffectedStadium> affected = new ArrayList<>();
        // Only a stadium whose own minimum is at most the higher new fee can be newly hidden.
        long ceiling = Math.max(booking, team);
        for (Stadium stadium : stadiumRepository.findByMinBookingAmountLessThanEqual(ceiling)) {
            if (stadium.getMinBookingAmount() > 0) {
                affected(stadium, stadium.getMinBookingAmount(), stadium.getMinBookingAmount(), false,
                        oldBooking, booking, oldTeam, team, affected);
            }
        }
        boolean defaultBookingHidden = defaultMinimum <= booking;
        boolean defaultTeamHidden = defaultMinimum <= team;
        if (defaultBookingHidden || defaultTeamHidden) {
            for (Stadium stadium : stadiumRepository.findByMinBookingAmountIsNull()) {
                affected(stadium, oldDefault, defaultMinimum, true, oldBooking, booking, oldTeam, team, affected);
            }
        }
        long share = EXAMPLE_PITCH_PRICE / 2;
        return SettingsPreviewResponse.builder()
                .bookingServiceFee(booking)
                .teamGamePlatformFee(team)
                .defaultMinBookingAmount(defaultMinimum)
                .examplePitchPrice(EXAMPLE_PITCH_PRICE)
                .exampleBookingTotal(EXAMPLE_PITCH_PRICE + booking)
                .exampleTeamShare(share)
                .exampleTeamTotal(share + team)
                .defaultMinimumHiddenForBookings(defaultBookingHidden)
                .defaultMinimumHiddenForTeams(defaultTeamHidden)
                .affectedStadiums(affected)
                .build();
    }

    /** Adds the stadium when a minimum offered before (above the old fee) would be hidden now. */
    private static void affected(Stadium stadium, long minimumBefore, long minimumAfter, boolean usesDefault,
                                 long oldBooking, long booking, long oldTeam, long team,
                                 List<SettingsPreviewResponse.AffectedStadium> out) {
        boolean bookingHidden = minimumBefore > oldBooking && minimumAfter <= booking;
        boolean teamHidden = minimumBefore > oldTeam && minimumAfter <= team;
        if (!bookingHidden && !teamHidden) {
            return;
        }
        out.add(SettingsPreviewResponse.AffectedStadium.builder()
                .id(stadium.getId())
                .name(stadium.getName())
                .status(stadium.getStatus())
                .minBookingAmount(minimumAfter)
                .usesDefault(usesDefault)
                .bookingMinimumHidden(bookingHidden)
                .teamMinimumHidden(teamHidden)
                .build());
    }

    // ---- Helpers ----

    private static final long TIYIN_PER_SOM = 100L;

    /** All-or-nothing: every supplied value is checked before the first write. */
    private void validate(UpdatePlatformSettingsRequest request) {
        requireFee("bookingServiceFee", request.getBookingServiceFee());
        requireFee("teamGamePlatformFee", request.getTeamGamePlatformFee());
        requireNotNegative("casualGameServiceFee", request.getCasualGameServiceFee());
        Long minimum = request.getDefaultMinBookingAmount();
        if (minimum != null && minimum <= 0) {
            throw new BadRequestException("defaultMinBookingAmount must be more than 0");
        }
        if (minimum != null && minimum % TIYIN_PER_SOM != 0) {
            throw new BadRequestException("defaultMinBookingAmount must be a whole number of so'm");
        }
        Integer bps = request.getCardFeeBps();
        if (bps != null && (bps < 0 || bps > PlatformSettings.MAX_CARD_FEE_BPS)) {
            throw new BadRequestException("cardFeeBps must be between 0 and " + PlatformSettings.MAX_CARD_FEE_BPS);
        }
    }

    /** A booking or team fee: whole so'm, 0 to 100 000 so'm. */
    private static void requireFee(String field, Long value) {
        if (value == null) {
            return;
        }
        if (value < 0 || value > PlatformSettings.MAX_SERVICE_FEE) {
            throw new BadRequestException(field + " must be between 0 and "
                    + Soum.of(PlatformSettings.MAX_SERVICE_FEE));
        }
        if (value % TIYIN_PER_SOM != 0) {
            throw new BadRequestException(field + " must be a whole number of so'm");
        }
    }

    private void requireNotNegative(String field, Long value) {
        if (value != null && value < 0) {
            throw new BadRequestException(field + " must not be negative");
        }
    }
}
