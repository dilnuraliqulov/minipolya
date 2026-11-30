package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.dto.request.CreateBookingSeriesRequest;
import uz.minipolya.minipolya_backend.dto.response.BookingSeriesResponse;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.BookingSeries;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.ForbiddenException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.BookingSeriesMapper;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.BookingSeriesRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.util.WeeklyHours;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Recurring bookings. A series generates pending bookings for a rolling 2-week
 * window; each generated booking uses the CURRENT price. Unavailable slots are
 * skipped, never retried. Reuses the existing {@code booking_series_id} column
 * on bookings (added in step 8).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookingSeriesService {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final String STATUS_APPROVED = "approved";
    private static final int WINDOW_WEEKS = 2;

    private final BookingSeriesRepository seriesRepository;
    private final StadiumRepository stadiumRepository;
    private final UserRepository userRepository;
    private final BookingRepository bookingRepository;
    private final BookingPriceCalculator bookingPriceCalculator;
    private final BookingSeriesMapper seriesMapper;
    private final BookingService bookingService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AppProperties appProperties;
    private final StadiumClosureService closureService;
    private final CardPricing cardPricing;

    @Transactional
    public BookingSeriesResponse createSeries(CreateBookingSeriesRequest request, UUID userId) {
        Stadium stadium = stadiumRepository.findByIdAndStatus(request.getStadiumId(), STATUS_APPROVED)
                .filter(Stadium::isActive)
                .orElseThrow(() -> new ResourceNotFoundException("Stadium not available"));

        requireNotOwnStadium(stadium, userId);

        BookingWindowValidator.requireOneHour(request.getDuration());
        LocalTime startTime = request.getStartTime();
        if (startTime.getMinute() != 0 || startTime.getSecond() != 0 || startTime.getNano() != 0) {
            throw new BadRequestException("Booking must start on the hour");
        }
        // The series' dayOfWeek is the WORKING day, so an hour after midnight (Wednesday
        // 08:00-02:00 at 01:00) is Wednesday's, and happens on the Thursday date.
        WeeklyHours.Day day = stadium.weeklyHours().day(request.getDayOfWeek());
        if (!day.containsSlot(startTime)) {
            throw new BadRequestException(BookingWindowValidator.NOT_OPEN);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        BookingSeries series = seriesRepository.save(BookingSeries.builder()
                .user(user)
                .stadium(stadium)
                .dayOfWeek(request.getDayOfWeek())
                .startTime(startTime)
                .durationHours(Booking.HOURS)
                .isActive(true)
                .build());

        List<LocalDate> occurrences = nextOccurrences(series, WINDOW_WEEKS);
        for (LocalDate date : occurrences) {
            tryGenerateBooking(series, date);
        }

        auditService.record(AuditEntry.player(userId, AuditAction.BOOKING_SERIES_CREATED)
                .entity(AuditEntityType.BOOKING_SERIES, series.getId(), AuditLabels.bookingSeries(series))
                .created("dayOfWeek", series.getDayOfWeek())
                .created("startTime", series.getStartTime())
                .created("durationHours", series.getDurationHours()));
        log.info("Booking series created: id={} userId={} stadiumId={} day={} {}",
                series.getId(), userId, stadium.getId(), series.getDayOfWeek(), startTime);
        return toResponse(series, occurrences.isEmpty() ? null : occurrences.get(0));
    }

    @Transactional(readOnly = true)
    public List<BookingSeriesResponse> getMySeries(UUID userId) {
        return seriesRepository.findByUserIdAndIsActiveTrue(userId).stream()
                .map(s -> toResponse(s, nextOccurrences(s, 1).get(0)))
                .toList();
    }

    @Transactional
    public void cancelSeries(UUID seriesId, UUID userId) {
        BookingSeries series = seriesRepository.findById(seriesId)
                .orElseThrow(() -> new ResourceNotFoundException("Series not found"));
        if (!series.getUser().getId().equals(userId)) {
            throw new ForbiddenException("This series does not belong to you");
        }
        series.setActive(false);
        seriesRepository.save(series);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        for (Booking booking : bookingRepository.findByBookingSeriesId(seriesId)) {
            boolean active = "pending".equals(booking.getStatus()) || "confirmed".equals(booking.getStatus());
            if (active && booking.getStartsAt().isAfter(now)) {
                bookingService.cancelByUser(userId, booking.getId(), "Recurring series cancelled");
            }
        }
        auditService.record(AuditEntry.player(userId, AuditAction.BOOKING_SERIES_CANCELLED)
                .entity(AuditEntityType.BOOKING_SERIES, seriesId, AuditLabels.bookingSeries(series))
                .change("isActive", true, false));
        log.info("Booking series cancelled: id={} userId={}", seriesId, userId);
    }

    /** Called daily by BookingSeriesJob to keep the rolling 2-week window filled. */
    @Transactional
    public void generateUpcomingBookings() {
        for (BookingSeries series : seriesRepository.findByIsActiveTrue()) {
            List<LocalDate> occurrences = nextOccurrences(series, WINDOW_WEEKS);
            // An occurrence is a WORKING date; a booking stores its real instant, which for an
            // hour after midnight falls on the next date. Compare the two as working dates, or
            // the job would never recognise what it already generated.
            int offset = nightOffset(series);
            Set<LocalDate> existingDates = bookingRepository.findByBookingSeriesId(series.getId()).stream()
                    .map(b -> b.getStartsAt().atZoneSameInstant(TASHKENT).toLocalDate().minusDays(offset))
                    .collect(Collectors.toSet());

            for (LocalDate date : occurrences) {
                if (existingDates.contains(date)) {
                    continue; // idempotent: already generated for this date
                }
                boolean created = tryGenerateBooking(series, date);
                notifyGeneration(series, date, created);
            }
        }
    }

    // ---- Helpers ----

    /**
     * An owner must not take their own pitch through the player flow — they add a
     * manual booking instead, which is confirmed immediately and needs no hold.
     */
    private void requireNotOwnStadium(Stadium stadium, UUID userId) {
        if (stadium.getOwner().getId().equals(userId)) {
            throw new ForbiddenException(
                    "You cannot book your own stadium; add a manual booking instead");
        }
    }

    /**
     * @param date the WORKING date of the occurrence; an hour after midnight happens on
     *             the following calendar date
     * @return true if a booking was created, false if the slot was taken or closed
     */
    private boolean tryGenerateBooking(BookingSeries series, LocalDate date) {
        Stadium stadium = series.getStadium();
        // One hour, whatever an older series row says: every booking is one slot.
        LocalDate realDate = date.plusDays(nightOffset(series));
        OffsetDateTime startsAt = realDate.atTime(series.getStartTime()).atZone(TASHKENT).toOffsetDateTime();
        OffsetDateTime endsAt = startsAt.plusHours(Booking.HOURS);

        if (bookingRepository.existsActiveOverlap(stadium.getId(), startsAt, endsAt)) {
            return false;
        }
        // The closure is asked about the WORKING day, so a full-day closure covers the night too.
        if (closureService.isClosedAt(stadium.getId(), date, series.getStartTime())) {
            return false; // a closure covers the hour — skip, same as availability
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        // CURRENT pricing: the owner's price of the slot, and its player price.
        long price = bookingPriceCalculator.hourPrice(stadium, startsAt);
        Booking booking = Booking.builder()
                .stadium(stadium)
                .user(series.getUser())
                .source("app")
                .status("pending")
                .startsAt(startsAt)
                .endsAt(endsAt)
                .durationHours(Booking.HOURS)
                .price(price)
                // P + S, S frozen on the booking like any app booking's.
                .cardPrice(price + cardPricing.bookingServiceFee())
                .serviceFee(cardPricing.bookingServiceFee())
                .bookingSeriesId(series.getId())
                .expiresAt(now.plusMinutes(appProperties.getBooking().getHoldExpiryMinutes()))
                .build();
        try {
            bookingRepository.saveAndFlush(booking);
            return true;
        } catch (DataIntegrityViolationException ex) {
            return false; // EXCLUDE caught a concurrent overlap
        }
    }

    /**
     * Whether this series' hour falls after midnight, so its booking happens on the day
     * after the working date: 1 when it does, 0 otherwise.
     */
    private int nightOffset(BookingSeries series) {
        return series.getStadium().weeklyHours().day(series.getDayOfWeek())
                .isAfterMidnight(series.getStartTime()) ? 1 : 0;
    }

    /**
     * The next {@code count} <b>working</b> dates of the series' weekday whose hour has not
     * started yet (Tashkent). The comparison is on the real instant, so a 01:00 slot of
     * today's working day — which happens tomorrow morning — still counts as ahead.
     */
    private List<LocalDate> nextOccurrences(BookingSeries series, int count) {
        ZonedDateTime now = ZonedDateTime.now(TASHKENT);
        LocalDate cursor = now.toLocalDate();
        int targetJava = series.getDayOfWeek() + 1; // app 0=Mon..6=Sun -> java 1=Mon..7=Sun
        int diff = (targetJava - cursor.getDayOfWeek().getValue() + 7) % 7;
        LocalDate first = cursor.plusDays(diff);
        if (diff == 0) {
            ZonedDateTime start = first.plusDays(nightOffset(series))
                    .atTime(series.getStartTime()).atZone(TASHKENT);
            if (!start.isAfter(now)) {
                first = first.plusWeeks(1); // today's slot already started
            }
        }
        List<LocalDate> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(first.plusWeeks(i));
        }
        return result;
    }

    private void notifyGeneration(BookingSeries series, LocalDate date, boolean created) {
        UUID userId = series.getUser().getId();
        String stadiumName = series.getStadium().getName();
        try {
            if (created) {
                notificationService.notify(userId, Notification.Type.BOOKING_REMINDER,
                        "Повторяющаяся бронь",
                        "Бронь в «" + stadiumName + "» на " + date + " создана. Оплатите в течение 10 минут.",
                        Notification.ReferenceType.BOOKING, series.getId());
            } else {
                notificationService.notify(userId, Notification.Type.BOOKING_CANCELLED,
                        "Повторяющаяся бронь",
                        "Бронь в «" + stadiumName + "» на " + date + " не создана — слот занят.",
                        Notification.ReferenceType.BOOKING, series.getId());
            }
        } catch (Exception ex) {
            log.warn("Series notification failed: {}", ex.toString());
        }
    }

    private BookingSeriesResponse toResponse(BookingSeries series, LocalDate nextBookingDate) {
        BookingSeriesResponse response = seriesMapper.toResponse(series);
        response.setNextBookingDate(nextBookingDate);
        return response;
    }
}
