package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uz.minipolya.minipolya_backend.dto.response.NotificationResponse;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.ForbiddenException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.NotificationMapper;
import uz.minipolya.minipolya_backend.repository.NotificationRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.telegram.BookingNotices;
import uz.minipolya.minipolya_backend.telegram.BookingNotices.Notice;
import uz.minipolya.minipolya_backend.telegram.BotTexts;
import uz.minipolya.minipolya_backend.telegram.TelegramHtml;

import java.time.LocalDate;
import java.util.UUID;
import java.util.function.Function;

/**
 * Creates in-app notifications and best-effort pushes them via Telegram.
 *
 * <p>{@link #notify} runs in its own transaction (REQUIRES_NEW) so a
 * notification failure, caught by callers, never poisons the business
 * transaction that triggered it.
 *
 * <p>The booking messages ({@link #bookingConfirmed} …) are written in the user's language by
 * {@link BookingNotices}, with buttons and, for a confirmation, the stadium's photo. They read
 * the booking first, in the caller's transaction, then save and send in a new one, like
 * {@link #notify}. The other messages are still Russian.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final TelegramBotService telegramBotService;
    private final NotificationMapper notificationMapper;
    private final BookingNotices bookingNotices;
    private final PlatformTransactionManager transactionManager;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Notification notify(UUID userId, Notification.Type type, String title, String message,
                               Notification.ReferenceType referenceType, UUID referenceId) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            log.warn("Skipping notification for missing user {}", userId);
            return null;
        }

        Notification notification = notificationRepository.save(Notification.builder()
                .userId(userId)
                .type(type)
                .title(title)
                .message(message)
                .referenceType(referenceType)
                .referenceId(referenceId)
                .build());

        if (user.getTelegramId() != null) {
            try {
                boolean sent = telegramBotService.sendMessage(user.getTelegramId(), format(title, message));
                if (sent) {
                    notification.setSentViaTelegram(true);
                    notificationRepository.save(notification);
                }
            } catch (Exception ex) {
                // A failed push must not fail the notification (user may have blocked the bot).
                log.warn("Telegram push failed for user {}: {}", userId, ex.toString());
            }
        }
        return notification;
    }

    // ---- Booking messages, in the user's language ----

    public void bookingConfirmed(Booking booking) {
        notifyBooker(booking, Notification.Type.BOOKING_CONFIRMED, bookingNotices.confirmed(booking));
    }

    /** {@code booker}: the one who booked (sees what is left to pay), or a player of its game. */
    public void bookingReminder(UUID userId, Booking booking, boolean booker) {
        deliver(userId, Notification.Type.BOOKING_REMINDER, Notification.ReferenceType.BOOKING,
                booking.getId(), bookingNotices.reminder(booking, booker));
    }

    public void bookingCancelledByUser(Booking booking, long refund, long paidBefore) {
        notifyBooker(booking, Notification.Type.BOOKING_CANCELLED,
                bookingNotices.cancelledByUser(booking, refund, paidBefore));
    }

    public void bookingCancelledByOwner(Booking booking, long refund) {
        notifyBooker(booking, Notification.Type.BOOKING_CANCELLED, bookingNotices.cancelledByOwner(booking, refund));
    }

    public void bookingSlotTaken(Booking booking, long refund) {
        notifyBooker(booking, Notification.Type.BOOKING_CANCELLED, bookingNotices.slotTaken(booking, refund));
    }

    public void bookingExpired(Booking booking) {
        notifyBooker(booking, Notification.Type.BOOKING_EXPIRED, bookingNotices.expired(booking));
    }

    /** A recurring booking's week: made and waiting for payment, or not made because the hour was taken. */
    public void seriesGenerated(UUID userId, UUID seriesId, UUID stadiumId, String stadiumName,
                                LocalDate date, boolean created) {
        deliver(userId, created ? Notification.Type.BOOKING_REMINDER : Notification.Type.BOOKING_CANCELLED,
                Notification.ReferenceType.BOOKING, seriesId,
                bookingNotices.series(stadiumName, date, created, stadiumId));
    }

    // ---- Team games: to a team's captain (or the pitch's owner), in their language ----

    public void teamGameConfirmed(UUID leaderId, Game game, GameTeam team, String opponentName) {
        gameNotice(leaderId, Notification.Type.GAME_CONFIRMED, game,
                bookingNotices.teamConfirmed(game, team, opponentName));
    }

    public void teamGameOpponentLeft(UUID leaderId, Game game) {
        gameNotice(leaderId, Notification.Type.GAME_OPPONENT_LEFT, game, bookingNotices.teamOpponentLeft(game));
    }

    public void teamGameYouLeft(UUID leaderId, Game game, boolean refunded) {
        gameNotice(leaderId, Notification.Type.GAME_CANCELLED, game, bookingNotices.teamYouLeft(game, refunded));
    }

    public void teamGameEnded(UUID leaderId, Game game, BookingNotices.Ended why) {
        gameNotice(leaderId, Notification.Type.GAME_CANCELLED, game, bookingNotices.teamEnded(game, why));
    }

    public void teamGameSlotFreed(UUID ownerId, Game game) {
        gameNotice(ownerId, Notification.Type.BOOKING_CANCELLED, game, bookingNotices.teamSlotFreed(game));
    }

    private void gameNotice(UUID userId, Notification.Type type, Game game, Function<String, Notice> content) {
        deliver(userId, type, Notification.ReferenceType.GAME, game.getId(), content);
    }

    private void notifyBooker(Booking booking, Notification.Type type, Function<String, Notice> content) {
        if (booking.getUser() != null) {
            deliver(booking.getUser().getId(), type, Notification.ReferenceType.BOOKING, booking.getId(), content);
        }
    }

    /** Saves the message in the user's language and pushes it, in a transaction of its own. */
    private void deliver(UUID userId, Notification.Type type, Notification.ReferenceType referenceType,
                         UUID referenceId, Function<String, Notice> content) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> {
            User user = userRepository.findById(userId).orElse(null);
            if (user == null) {
                log.warn("Skipping notification for missing user {}", userId);
                return;
            }
            Notice notice = content.apply(BotTexts.language(user.getLanguage()));
            Notification notification = notificationRepository.save(Notification.builder()
                    .userId(userId)
                    .type(type)
                    .title(notice.title())
                    .message(notice.plainText())
                    .referenceType(referenceType)
                    .referenceId(referenceId)
                    .build());
            if (user.getTelegramId() != null) {
                try {
                    if (telegramBotService.sendNotice(user.getTelegramId(), notice)) {
                        notification.setSentViaTelegram(true);
                        notificationRepository.save(notification);
                    }
                } catch (Exception ex) {
                    log.warn("Telegram push failed for user {}: {}", userId, ex.toString());
                }
            }
        });
    }

    @Transactional(readOnly = true)
    public Page<NotificationResponse> getNotifications(UUID userId, Pageable pageable) {
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable)
                .map(notificationMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public int getUnreadCount(UUID userId) {
        return notificationRepository.countByUserIdAndIsReadFalse(userId);
    }

    @Transactional
    public void markAsRead(UUID notificationId, UUID userId) {
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new ResourceNotFoundException("Notification not found"));
        if (!notification.getUserId().equals(userId)) {
            throw new ForbiddenException("This notification does not belong to you");
        }
        notification.setRead(true);
        notificationRepository.save(notification);
    }

    @Transactional
    public void markAllAsRead(UUID userId) {
        notificationRepository.markAllAsRead(userId);
    }

    private String format(String title, String message) {
        // Sent as HTML: a stadium or team name may hold & or <, which would break the message.
        return "<b>" + TelegramHtml.escape(title) + "</b>\n" + TelegramHtml.escape(message);
    }
}
