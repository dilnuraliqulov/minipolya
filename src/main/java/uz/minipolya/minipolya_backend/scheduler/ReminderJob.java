package uz.minipolya.minipolya_backend.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.GameParticipantRepository;
import uz.minipolya.minipolya_backend.repository.NotificationRepository;
import uz.minipolya.minipolya_backend.service.NotificationService;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * Sends a reminder ~2 hours before each confirmed booking. Runs every 30
 * minutes and targets starts within [now+1.5h, now+2.5h], covering the window
 * once; idempotent via an existing-reminder check per booking.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReminderJob {


    private final BookingRepository bookingRepository;
    private final NotificationRepository notificationRepository;
    private final GameParticipantRepository participantRepository;
    private final NotificationService notificationService;

    @Scheduled(cron = "0 */30 * * * *")
    public void sendReminders() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<Booking> upcoming = bookingRepository.findByStatusAndStartsAtBetween(
                "confirmed", now.plusMinutes(90), now.plusMinutes(150));

        for (Booking booking : upcoming) {
            if (notificationRepository.existsByReferenceTypeAndReferenceIdAndType(
                    Notification.ReferenceType.BOOKING, booking.getId(), Notification.Type.BOOKING_REMINDER)) {
                continue; // already reminded for this booking
            }
            UUID bookerId = booking.getUser() != null ? booking.getUser().getId() : null;
            if (bookerId != null) {
                safeNotify(bookerId, booking, true);
            }
            if (booking.getGameId() != null) {
                for (GameParticipant participant : participantRepository.findByGameId(booking.getGameId())) {
                    UUID playerId = participant.getUser().getId();
                    if (!playerId.equals(bookerId)) {
                        safeNotify(playerId, booking, false);
                    }
                }
            }
        }
    }

    private void safeNotify(UUID userId, Booking booking, boolean booker) {
        try {
            notificationService.bookingReminder(userId, booking, booker);
        } catch (Exception ex) {
            log.warn("Reminder notification failed for user {}: {}", userId, ex.toString());
        }
    }
}
