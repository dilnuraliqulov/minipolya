package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.dto.request.UpdatePlatformSettingsRequest;
import uz.minipolya.minipolya_backend.dto.response.PlatformSettingsResponse;
import uz.minipolya.minipolya_backend.dto.response.SettingsPreviewResponse;
import uz.minipolya.minipolya_backend.entity.PlatformSettings;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.mapper.PlatformSettingsMapperImpl;
import uz.minipolya.minipolya_backend.repository.PlatformSettingsRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The default minimum (every stadium without its own uses it), and the preview an admin sees
 * before a fee change: the example price and the stadiums whose minimum would no longer be
 * above the new fee. A fee above a minimum is no longer refused — that minimum's option is
 * hidden until it is raised, and the preview says so first.
 */
class DefaultMinimumSettingsTest {

    private static final UUID ADMIN_ID = UUID.randomUUID();

    private PlatformSettingsRepository repository;
    private StadiumRepository stadiums;
    private AuditService auditService;
    private PlatformSettingsService service;
    private PlatformSettings row;

    @BeforeEach
    void setUp() {
        repository = mock(PlatformSettingsRepository.class);
        stadiums = mock(StadiumRepository.class);
        auditService = mock(AuditService.class);
        service = new PlatformSettingsService(repository, new PlatformSettingsMapperImpl(), auditService, stadiums);
        row = PlatformSettings.builder().id(UUID.randomUUID()).build();
        when(repository.findAll()).thenReturn(List.of(row));
        when(repository.save(any(PlatformSettings.class))).thenAnswer(inv -> inv.getArgument(0));
        when(stadiums.findByMinBookingAmountLessThanEqual(anyLong())).thenReturn(List.of());
        when(stadiums.findByMinBookingAmountIsNull()).thenReturn(List.of());
    }

    @Test
    void theDefaultIsFiftyThousandSoum() {
        assertThat(PlatformSettings.builder().build().getDefaultMinBookingAmount()).isEqualTo(5_000_000L);
        assertThat(service.get().getDefaultMinBookingAmount()).isEqualTo(5_000_000L);
    }

    @Test
    void anAdminChangesTheDefaultAndItIsAudited() {
        PlatformSettingsResponse response = service.update(
                UpdatePlatformSettingsRequest.builder().defaultMinBookingAmount(6_000_000L).build(), ADMIN_ID);

        assertThat(response.getDefaultMinBookingAmount()).isEqualTo(6_000_000L);
        ArgumentCaptor<AuditEntry> audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditService).record(audit.capture());
        assertThat(audit.getValue().getChanges()).anySatisfy(c -> {
            assertThat(c.field()).isEqualTo("defaultMinBookingAmount");
            assertThat(c.oldValue()).isEqualTo(5_000_000L);
            assertThat(c.newValue()).isEqualTo(6_000_000L);
        });
    }

    @Test
    void theDefaultIsWholeSomAndAboveZero() {
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().defaultMinBookingAmount(0L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class).hasMessage("defaultMinBookingAmount must be more than 0");
        assertThatThrownBy(() -> service.update(
                UpdatePlatformSettingsRequest.builder().defaultMinBookingAmount(5_000_050L).build(), ADMIN_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("defaultMinBookingAmount must be a whole number of so'm");
        verify(repository, never()).save(any());
    }

    @Test
    void aFeeAtOrAboveTheDefaultIsAllowedNowTheOptionIsHiddenInstead() {
        PlatformSettingsResponse response = service.update(
                UpdatePlatformSettingsRequest.builder().teamGamePlatformFee(5_000_000L).build(), ADMIN_ID);

        assertThat(response.getTeamGamePlatformFee()).isEqualTo(5_000_000L);
        assertThat(new CardPricing(() -> row).teamQuote(20_000_000L, null,
                uz.minipolya.minipolya_backend.entity.GameParticipant.Side.A).minimumOffered()).isFalse();
    }

    @Test
    void thePreviewShowsTheExampleAndWritesNothing() {
        SettingsPreviewResponse preview = service.preview(
                UpdatePlatformSettingsRequest.builder().bookingServiceFee(700_000L).build());

        assertThat(preview.getExamplePitchPrice()).isEqualTo(20_000_000L);
        assertThat(preview.getExampleBookingTotal()).isEqualTo(20_700_000L);   // 200 000 + 7 000
        assertThat(preview.getExampleTeamShare()).isEqualTo(10_000_000L);
        assertThat(preview.getExampleTeamTotal()).isEqualTo(12_500_000L);      // 100 000 + 25 000
        assertThat(preview.getAffectedStadiums()).isEmpty();
        verify(repository, never()).save(any());
        verify(auditService, never()).record(any());
    }

    @Test
    void thePreviewListsTheStadiumsWhoseMinimumWouldNoLongerBeAboveTheNewFee() {
        Stadium low = stadium("Low", 3_000_000L);        // 30 000: above 25 000 today, not above 40 000
        Stadium already = stadium("Already", 2_000_000L); // 20 000: hidden for teams already
        Stadium onDefault = stadium("Default", null);
        when(stadiums.findByMinBookingAmountLessThanEqual(4_000_000L)).thenReturn(List.of(low, already));
        when(stadiums.findByMinBookingAmountIsNull()).thenReturn(List.of(onDefault));

        SettingsPreviewResponse preview = service.preview(UpdatePlatformSettingsRequest.builder()
                .teamGamePlatformFee(4_000_000L).build());

        assertThat(preview.getAffectedStadiums()).extracting(SettingsPreviewResponse.AffectedStadium::getName)
                .containsExactly("Low");
        assertThat(preview.getAffectedStadiums().getFirst().isTeamMinimumHidden()).isTrue();
        assertThat(preview.getAffectedStadiums().getFirst().isBookingMinimumHidden()).isFalse();
        assertThat(preview.isDefaultMinimumHiddenForTeams()).isFalse();

        // A team fee at the default minimum hides it at every stadium using the default.
        SettingsPreviewResponse atDefault = service.preview(UpdatePlatformSettingsRequest.builder()
                .teamGamePlatformFee(5_000_000L).build());
        assertThat(atDefault.isDefaultMinimumHiddenForTeams()).isTrue();
        assertThat(atDefault.getAffectedStadiums()).extracting(SettingsPreviewResponse.AffectedStadium::getName)
                .contains("Default");
    }

    @Test
    void theEffectiveMinimumIsTheStadiumsOwnOrTheDefault() {
        CardPricing pricing = new CardPricing(() -> row);

        assertThat(pricing.effectiveMinimum(null)).isEqualTo(5_000_000L);
        assertThat(pricing.effectiveMinimum(7_000_000L)).isEqualTo(7_000_000L);
        // Kept as it is even at or below a fee: the quote then offers only full, and says why.
        assertThat(pricing.effectiveMinimum(2_500_000L)).isEqualTo(2_500_000L);
    }

    private static Stadium stadium(String name, Long minimum) {
        return Stadium.builder().id(UUID.randomUUID()).name(name).status("approved").minBookingAmount(minimum).build();
    }
}
