package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditChange;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.Audited;
import uz.minipolya.minipolya_backend.dto.request.UpdatePlatformSettingsRequest;
import uz.minipolya.minipolya_backend.dto.response.PlatformSettingsResponse;
import uz.minipolya.minipolya_backend.entity.PlatformSettings;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.mapper.PlatformSettingsMapper;
import uz.minipolya.minipolya_backend.mapper.PlatformSettingsMapperImpl;
import uz.minipolya.minipolya_backend.repository.PlatformSettingsRepository;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformSettingsServiceTest {

    private static final UUID SETTINGS_ID = UUID.randomUUID();
    private static final UUID ADMIN_ID = UUID.randomUUID();

    private PlatformSettingsRepository repository;
    private AuditService auditService;
    private PlatformSettingsService service;

    @BeforeEach
    void setUp() {
        repository = mock(PlatformSettingsRepository.class);
        auditService = mock(AuditService.class);
        PlatformSettingsMapper mapper = new PlatformSettingsMapperImpl();
        service = new PlatformSettingsService(repository, mapper, auditService,
                mock(uz.minipolya.minipolya_backend.repository.StadiumRepository.class));

        when(repository.findAll()).thenReturn(List.of(settings()));
        when(repository.save(any(PlatformSettings.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    /** The row seeded by changeset 021. */
    private PlatformSettings settings() {
        return PlatformSettings.builder()
                .id(SETTINGS_ID)
                .teamGamePlatformFee(2_500_000L)
                .casualGameServiceFee(0L)
                .build();
    }

    @Test
    void readsTheSeededDefaults() {
        PlatformSettingsResponse response = service.get();

        assertThat(response.getTeamGamePlatformFee()).isEqualTo(2_500_000L);
        assertThat(response.getCasualGameServiceFee()).isZero();
    }

    @Test
    void updateAppliesOnlyTheProvidedFields() {
        PlatformSettingsResponse response = service.update(
                UpdatePlatformSettingsRequest.builder().teamGamePlatformFee(3_000_000L).build(), ADMIN_ID);

        assertThat(response.getTeamGamePlatformFee()).isEqualTo(3_000_000L);
        assertThat(response.getCasualGameServiceFee()).isZero();
    }

    @Test
    void rejectsNegativeTeamGameFee() {
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().teamGamePlatformFee(-1L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("teamGamePlatformFee");

        verify(repository, never()).save(any());
    }

    @Test
    void rejectsNegativeCasualGameFee() {
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().casualGameServiceFee(-1L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("casualGameServiceFee");

        verify(repository, never()).save(any());
    }

    @Test
    void updateAuditsEveryChangedFieldWithItsOldAndNewValue() {
        service.update(UpdatePlatformSettingsRequest.builder()
                .teamGamePlatformFee(3_000_000L)
                .build(), ADMIN_ID);

        AuditEntry entry = Audited.one(auditService, AuditAction.SETTINGS_CHANGED);
        assertThat(entry.getActorId()).isEqualTo(ADMIN_ID);
        assertThat(entry.getEntityType()).isEqualTo("platform_settings");
        assertThat(entry.getEntityId()).isEqualTo(SETTINGS_ID);
        // Untouched fields are not reported as changes.
        assertThat(entry.getChanges()).containsExactly(
                new AuditChange("teamGamePlatformFee", 2_500_000L, 3_000_000L));
    }

    @Test
    void updateThatChangesNothingIsNotAudited() {
        service.update(UpdatePlatformSettingsRequest.builder().teamGamePlatformFee(2_500_000L).build(), ADMIN_ID);

        assertThat(Audited.entries(auditService)).isEmpty();
    }

    @Test
    void theCardFeeDefaultsTo150BpsAndTheBookingFeeTo5000Som() {
        PlatformSettingsResponse response = service.get();

        assertThat(response.getCardFeeBps()).isEqualTo(150);
        assertThat(response.getBookingServiceFee()).isEqualTo(500_000L);
    }

    @Test
    void changingTheFeesIsAuditedWithOldAndNewValues() {
        PlatformSettingsResponse response = service.update(UpdatePlatformSettingsRequest.builder()
                .cardFeeBps(200).bookingServiceFee(700_000L).teamGamePlatformFee(3_000_000L).build(), ADMIN_ID);

        assertThat(response.getCardFeeBps()).isEqualTo(200);
        assertThat(response.getBookingServiceFee()).isEqualTo(700_000L);
        AuditEntry entry = Audited.one(auditService, AuditAction.SETTINGS_CHANGED);
        assertThat(entry.getActorId()).isEqualTo(ADMIN_ID);
        assertThat(entry.getChanges()).containsExactly(
                new AuditChange("bookingServiceFee", 500_000L, 700_000L),
                new AuditChange("teamGamePlatformFee", 2_500_000L, 3_000_000L),
                new AuditChange("cardFeeBps", 150L, 200L));
    }

    @Test
    void rejectsACardFeeOutsideZeroToTenPercent() {
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().cardFeeBps(1001).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("cardFeeBps");
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().cardFeeBps(-1).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void theFeesAreWholeSomFromZeroTo100000() {
        assertThat(service.update(UpdatePlatformSettingsRequest.builder()
                .bookingServiceFee(0L).teamGamePlatformFee(10_000_000L).build(), ADMIN_ID)
                .getBookingServiceFee()).isZero();
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().bookingServiceFee(10_000_100L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("bookingServiceFee must be between 0 and 100 000 so'm");
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().bookingServiceFee(-100L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("bookingServiceFee");
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().teamGamePlatformFee(2_500_050L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("teamGamePlatformFee must be a whole number of so'm");
    }

    @Test
    void readingSeedsTheRowWhenTheTableIsEmpty() {
        when(repository.findAll()).thenReturn(List.of());

        PlatformSettingsResponse response = service.get();

        assertThat(response.getTeamGamePlatformFee()).isEqualTo(2_500_000L);
        assertThat(response.getCasualGameServiceFee()).isZero();
        verify(repository).save(any(PlatformSettings.class));
    }
}
