package uz.minipolya.minipolya_backend.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.Audited;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.service.AuditService;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GameCompletionJobTest {

    @Mock
    private GameRepository gameRepository;
    @Mock
    private AuditService auditService;

    @InjectMocks
    private GameCompletionJob job;

    private static Game confirmed() {
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).minusHours(3);
        return Game.builder()
                .id(UUID.randomUUID())
                .type("team_vs_team")
                .status("confirmed")
                .stadium(Stadium.builder().id(UUID.randomUUID()).name("Completion Arena").build())
                .startsAt(start)
                .endsAt(start.plusHours(1))
                .build();
    }

    @Test
    void completesEveryConfirmedGameThatHasAlreadyEnded() {
        Game a = confirmed();
        Game b = confirmed();
        when(gameRepository.findByStatusAndEndsAtBefore(eq("confirmed"), any(OffsetDateTime.class)))
                .thenReturn(List.of(a, b));

        job.completePlayedGames();

        assertThat(a.getStatus()).isEqualTo("completed");
        assertThat(b.getStatus()).isEqualTo("completed");
        verify(gameRepository).saveAll(List.of(a, b));
    }

    @Test
    void recordsEachCompletionInTheAuditLog() {
        Game game = confirmed();
        when(gameRepository.findByStatusAndEndsAtBefore(eq("confirmed"), any(OffsetDateTime.class)))
                .thenReturn(List.of(game));

        job.completePlayedGames();

        AuditEntry entry = Audited.one(auditService, AuditAction.GAME_COMPLETED);
        assertThat(entry.getEntityType()).isEqualTo(AuditEntityType.GAME);
        assertThat(entry.getEntityId()).isEqualTo(game.getId());
        assertThat(entry.getChanges()).singleElement().satisfies(change -> {
            assertThat(change.field()).isEqualTo("status");
            assertThat(change.oldValue()).isEqualTo("confirmed");
            assertThat(change.newValue()).isEqualTo("completed");
        });
    }

    @Test
    void doesNothingWhenNoConfirmedGameHasEnded() {
        when(gameRepository.findByStatusAndEndsAtBefore(eq("confirmed"), any(OffsetDateTime.class)))
                .thenReturn(List.of());

        job.completePlayedGames();

        verify(gameRepository, never()).saveAll(any());
        verify(auditService, never()).record(any());
    }
}
