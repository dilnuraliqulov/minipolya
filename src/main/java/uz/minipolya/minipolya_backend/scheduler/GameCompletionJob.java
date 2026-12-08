package uz.minipolya.minipolya_backend.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.service.AuditService;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Closes the game lifecycle the way {@link BookingCompletionJob} closes a booking's: every
 * 15 minutes it flips {@code confirmed} games whose {@code ends_at} has passed to
 * {@code completed}, the documented terminal state that nothing set before — so a played
 * game no longer shows as "confirmed" in the player's past games.
 *
 * <p>A completed game is over: its chat closes (it lives as long as a confirmed game) and
 * a booking cancellation no longer refunds it. What a team still owes stays markable —
 * cash, not-paid and their undo accept a completed game. Idempotent: once completed a
 * game no longer matches the query.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GameCompletionJob {

    private final GameRepository gameRepository;
    private final AuditService auditService;

    @Scheduled(fixedRate = 900_000)
    @Transactional
    public void completePlayedGames() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<Game> played = gameRepository.findByStatusAndEndsAtBefore("confirmed", now);
        if (played.isEmpty()) {
            return;
        }
        played.forEach(game -> game.setStatus("completed"));
        gameRepository.saveAll(played);
        for (Game game : played) {
            auditService.record(AuditEntry.system(AuditAction.GAME_COMPLETED)
                    .entity(AuditEntityType.GAME, game.getId(), AuditLabels.game(game))
                    .change("status", "confirmed", game.getStatus()));
        }
        log.info("Completed {} played game(s)", played.size());
    }
}
