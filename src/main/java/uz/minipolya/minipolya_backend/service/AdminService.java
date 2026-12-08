package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.dto.request.AdminUpdateStadiumStatusRequest;
import uz.minipolya.minipolya_backend.dto.request.AdminUpdateUserRequest;
import uz.minipolya.minipolya_backend.dto.response.AdminPlatformStatsResponse;
import uz.minipolya.minipolya_backend.dto.response.AdminStadiumResponse;
import uz.minipolya.minipolya_backend.dto.response.AdminUserResponse;
import uz.minipolya.minipolya_backend.dto.response.DailyBookingCountResponse;
import uz.minipolya.minipolya_backend.dto.response.OwnerRevenueResponse;
import uz.minipolya.minipolya_backend.dto.response.OwnerRevenueResponse.DailyRevenue;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.entity.OwnerApplication;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.repository.OwnerApplicationRepository;
import uz.minipolya.minipolya_backend.repository.PaymentRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Platform admin aggregation and management. Admin HTTP access is gated to
 * ROLE_ADMIN in SecurityConfig; this service adds the business rules (e.g. an
 * admin cannot drop their own admin flag). Date boundaries use Tashkent time;
 * platform revenue counts positive completed payments only.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminService {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final List<String> COUNTED_STATUSES = List.of("confirmed", "completed");
    private static final int MAX_STATUS_REASON = 500;
    /** D7: a stadium is approved only with at least this many photos. */
    public static final int MIN_PHOTOS_TO_APPROVE = 3;
    /** The overview chart's span: the last 30 days, today included. */
    private static final int CHART_DAYS = 30;

    private final UserRepository userRepository;
    private final StadiumRepository stadiumRepository;
    private final BookingRepository bookingRepository;
    private final PaymentRepository paymentRepository;
    private final GameRepository gameRepository;
    private final OwnerApplicationRepository ownerApplicationRepository;
    private final PaymentService paymentService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final GameService gameService;
    private final RevenueService revenueService;
    private final AdminStadiumService adminStadiumService;
    private final OwnerLegalDetailsService ownerLegalDetailsService;
    private final AdminUserService adminUserService;
    /** The overview's "today" and "now" (the stats and charts); a test pins it. */
    private final java.time.Clock clock;

    @Transactional(readOnly = true)
    public AdminPlatformStatsResponse getPlatformStats() {
        LocalDate today = uz.minipolya.minipolya_backend.util.TashkentDays.today(clock);
        OffsetDateTime todayStart = startOfDay(today);
        OffsetDateTime todayEnd = startOfDay(today.plusDays(1));
        LocalDate weekStartDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        OffsetDateTime weekStart = startOfDay(weekStartDate);
        OffsetDateTime weekEnd = startOfDay(weekStartDate.plusWeeks(1));
        OffsetDateTime monthStart = startOfDay(today.withDayOfMonth(1));
        OffsetDateTime monthEnd = startOfDay(today.withDayOfMonth(1).plusMonths(1));
        OffsetDateTime now = OffsetDateTime.now(clock);
        // Last month's 1st up to and including the same day of the month (its last day if
        // last month is shorter): the stretch this month's revenue so far is compared with.
        LocalDate previousMonthFirst = today.withDayOfMonth(1).minusMonths(1);
        OffsetDateTime previousMonthStart = startOfDay(previousMonthFirst);
        OffsetDateTime previousMonthToDateEnd = startOfDay(
                previousMonthFirst.plusDays(Math.min(today.getDayOfMonth(), previousMonthFirst.lengthOfMonth())));
        return AdminPlatformStatsResponse.builder()
                .totalUsers(userRepository.count())
                .totalOwners(userRepository.countByIsOwnerTrue())
                .newUsersToday(userRepository.countByCreatedAtAfter(todayStart))
                .newUsersThisWeek(userRepository.countByCreatedAtAfter(weekStart))
                .newUsersLast7Days(userRepository.countByCreatedAtAfter(now.minusDays(7)))
                .newUsersThisMonth(userRepository.countByCreatedAtAfter(monthStart))
                .totalStadiums(stadiumRepository.count())
                .approvedStadiums(stadiumRepository.countByStatus("approved"))
                .pendingStadiums(stadiumRepository.countByStatus("pending"))
                .blockedStadiums(stadiumRepository.countByStatus("blocked"))
                .rejectedStadiums(stadiumRepository.countByStatus("rejected"))
                .totalBookings(bookingRepository.countByStatusIn(COUNTED_STATUSES))
                .todayBookings(countedBookings(todayStart, todayEnd))
                .weekBookings(countedBookings(weekStart, weekEnd))
                .monthBookings(countedBookings(monthStart, monthEnd))
                // Card money kept, cash excluded: the same calculation as /api/admin/payments/summary.
                .totalRevenue(revenueService.total().appRevenue())
                .todayRevenue(appRevenue(todayStart, todayEnd))
                .weekRevenue(appRevenue(weekStart, weekEnd))
                .monthRevenue(appRevenue(monthStart, monthEnd))
                .totalGames(gameRepository.count())
                .activeGames(gameRepository.countByStatus("open"))
                .pendingOwnerApplications(ownerApplicationRepository.countByStatus(OwnerApplication.Status.PENDING))
                .pendingStadiumApprovals(stadiumRepository.countByStatus("pending"))
                .todayBookingsLastWeek(countedBookings(startOfDay(today.minusDays(7)), startOfDay(today.minusDays(6))))
                .previousMonthRevenueToDate(appRevenue(previousMonthStart, previousMonthToDateEnd))
                .newUsersPrevious7Days(userRepository.countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                        now.minusDays(14), now.minusDays(7)))
                .approvedStadiumsWeekAgo(adminStadiumService.approvedCountAt(now.minusDays(7)))
                .failedRefunds(paymentRepository.countByPaymentTypeAndStatus(
                        Payment.PaymentType.REFUND, Payment.Status.FAILED))
                .oldestFailedRefundAt(paymentRepository.findFirstByPaymentTypeAndStatusOrderByCreatedAtAsc(
                                Payment.PaymentType.REFUND, Payment.Status.FAILED)
                        .map(Payment::getCreatedAt)
                        .orElse(null))
                .build();
    }

    /**
     * The overview chart: card money kept on each of the last 30 Tashkent days, every day
     * present — the same calculation as the payments summary.
     */
    @Transactional(readOnly = true)
    public OwnerRevenueResponse getPlatformRevenue() {
        LocalDate today = uz.minipolya.minipolya_backend.util.TashkentDays.today(clock);
        LocalDate first = today.minusDays(CHART_DAYS - 1);
        Map<LocalDate, Long> bookings = dailyBookingCounts(first, today);
        List<DailyRevenue> daily = revenueService.daily(first, today).entrySet().stream()
                .map(e -> DailyRevenue.builder()
                        .date(e.getKey())
                        .revenue(e.getValue().appRevenue())
                        // The same figure as /stats/bookings-daily, which the chart should read.
                        .bookingCount(bookings.get(e.getKey()).intValue())
                        .build())
                .toList();
        return OwnerRevenueResponse.builder().stadiumId(null).dailyRevenue(daily).build();
    }

    /**
     * The overview chart: bookings starting on each of the last 30 Tashkent days, today
     * included, every day present — counted like {@code todayBookings} (confirmed or
     * completed).
     */
    @Transactional(readOnly = true)
    public List<DailyBookingCountResponse> getDailyBookings() {
        LocalDate today = uz.minipolya.minipolya_backend.util.TashkentDays.today(clock);
        return dailyBookingCounts(today.minusDays(CHART_DAYS - 1), today).entrySet().stream()
                .map(e -> DailyBookingCountResponse.builder().date(e.getKey()).bookingCount(e.getValue()).build())
                .toList();
    }

    /** Each day from {@code first} to {@code last}, both included, with its count — zero when none. */
    private Map<LocalDate, Long> dailyBookingCounts(LocalDate first, LocalDate last) {
        Map<LocalDate, Long> byDay = new LinkedHashMap<>();
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            byDay.put(day, 0L);
        }
        for (Object[] row : bookingRepository.countStartingPerTashkentDay(
                COUNTED_STATUSES, startOfDay(first), startOfDay(last.plusDays(1)))) {
            LocalDate day = row[0] instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) row[0];
            byDay.put(day, ((Number) row[1]).longValue());
        }
        return byDay;
    }

    /** Bookings counted by the overview (confirmed or completed) starting in {@code [from, to)}. */
    private long countedBookings(OffsetDateTime from, OffsetDateTime to) {
        return bookingRepository.countByStatusInAndStartsAtGreaterThanEqualAndStartsAtLessThan(
                COUNTED_STATUSES, from, to);
    }

    private long appRevenue(OffsetDateTime from, OffsetDateTime to) {
        return revenueService.between(from, to).revenue().appRevenue();
    }

    // ---- Users (the list is AdminUserService) ----

    @Transactional(readOnly = true)
    public AdminUserResponse getUser(UUID userId) {
        return buildUser(userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found")));
    }

    @Transactional
    public AdminUserResponse updateUser(UUID userId, AdminUpdateUserRequest request, UUID adminUserId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (Boolean.FALSE.equals(request.getIsAdmin()) && userId.equals(adminUserId)) {
            throw new BadRequestException("You cannot remove your own admin access");
        }
        if (Boolean.TRUE.equals(request.getIsBlocked()) && userId.equals(adminUserId)) {
            throw new BadRequestException("You cannot block yourself");
        }

        boolean wasOwner = user.isOwner();
        boolean wasAdmin = user.isAdmin();
        boolean wasBlocked = user.isBlocked();
        if (request.getIsOwner() != null) {
            user.setOwner(request.getIsOwner());
        }
        if (request.getIsAdmin() != null) {
            user.setAdmin(request.getIsAdmin());
        }
        if (request.getIsBlocked() != null) {
            user.setBlocked(request.getIsBlocked());
        }
        userRepository.save(user);

        String label = AuditLabels.user(user);
        if (wasOwner != user.isOwner() || wasAdmin != user.isAdmin()) {
            auditService.record(AuditEntry.admin(adminUserId, AuditAction.USER_ROLE_CHANGED)
                    .entity(AuditEntityType.USER, userId, label)
                    .change("isOwner", wasOwner, user.isOwner())
                    .change("isAdmin", wasAdmin, user.isAdmin())
                    .reason(request.getReason()));
        }
        if (wasBlocked != user.isBlocked()) {
            auditService.record(AuditEntry.admin(adminUserId,
                            user.isBlocked() ? AuditAction.USER_BLOCKED : AuditAction.USER_UNBLOCKED)
                    .entity(AuditEntityType.USER, userId, label)
                    .change("isBlocked", wasBlocked, user.isBlocked())
                    .reason(request.getReason()));
        }
        log.info("Admin {} updated user {}: owner={} admin={} blocked={}",
                adminUserId, userId, user.isOwner(), user.isAdmin(), user.isBlocked());
        return buildUser(user);
    }

    // ---- Stadiums (the list and detail are AdminStadiumService) ----

    @Transactional
    public AdminStadiumResponse updateStadiumStatus(UUID stadiumId, AdminUpdateStadiumStatusRequest request,
                                                    UUID adminUserId) {
        Stadium stadium = stadiumRepository.findById(stadiumId)
                .orElseThrow(() -> new ResourceNotFoundException("Stadium not found"));
        String status = request.getStatus().trim();
        String reason = request.getReason() == null || request.getReason().isBlank() ? null : request.getReason().trim();
        String oldStatus = stadium.getStatus();
        String oldReason = stadium.getStatusReason();
        boolean turnedDown = "rejected".equals(status) || "blocked".equals(status);
        if (turnedDown && reason == null) {
            throw new BadRequestException("reason is required");
        }
        if (reason != null && reason.length() > MAX_STATUS_REASON) {
            throw new BadRequestException("reason must be at most 500 characters");
        }
        if ("rejected".equals(status) && !"pending".equals(oldStatus)) {
            throw new BadRequestException("Only a pending stadium can be rejected");
        }
        if ("approved".equals(status) && !"approved".equals(oldStatus)) {
            // Players will pay this owner by card: the payouts need a signed ATMOS contract.
            ownerLegalDetailsService.requireSignedContract(stadium.getOwner().getId());
            // Then the photos (D7): players choose by them; the upload comes after creation, so it
            // is checked here, not on create. Checked after the contract, the slower thing to fix.
            if (stadium.getPhotos().size() < MIN_PHOTOS_TO_APPROVE) {
                throw new BadRequestException("A stadium needs at least " + MIN_PHOTOS_TO_APPROVE
                        + " photos to be approved");
            }
        }
        stadium.setStatus(status);
        // The owner sees why it was turned down; approving or reopening clears it.
        stadium.setStatusReason(turnedDown ? reason : null);
        stadiumRepository.save(stadium);
        UUID ownerId = stadium.getOwner().getId();
        if (!status.equals(oldStatus) || !Objects.equals(oldReason, stadium.getStatusReason())) {
            auditService.record(AuditEntry.admin(adminUserId, statusAction(oldStatus, status))
                    .entity(AuditEntityType.STADIUM, stadiumId, AuditLabels.stadium(stadium))
                    .change("status", oldStatus, status)
                    .change("statusReason", oldReason, stadium.getStatusReason())
                    .reason(reason));
        }

        switch (status) {
            case "approved" -> {
                User owner = stadium.getOwner();
                if (!owner.isOwner()) {
                    owner.setOwner(true);
                    userRepository.save(owner);
                    auditService.record(AuditEntry.admin(adminUserId, AuditAction.USER_ROLE_CHANGED)
                            .entity(AuditEntityType.USER, owner.getId(), AuditLabels.user(owner))
                            .change("isOwner", false, true)
                            .reason("Stadium approved: " + stadium.getName()));
                }
                notify(ownerId, Notification.Type.STADIUM_APPROVED, "Стадион одобрен",
                        "Ваш стадион «" + stadium.getName() + "» одобрен!",
                        Notification.ReferenceType.STADIUM, stadiumId);
            }
            case "rejected" -> notify(ownerId, Notification.Type.STADIUM_REJECTED, "Стадион отклонён",
                    "Ваш стадион «" + stadium.getName() + "» отклонён. Причина: " + reason,
                    Notification.ReferenceType.STADIUM, stadiumId);
            case "blocked" -> {
                notify(ownerId, Notification.Type.STADIUM_REJECTED, "Стадион заблокирован",
                        "Ваш стадион «" + stadium.getName() + "» заблокирован. Причина: " + reason,
                        Notification.ReferenceType.STADIUM, stadiumId);
                cancelFutureBookings(stadium, reason);
            }
            default -> {
                // pending: nothing beyond the status itself, which is audited above.
            }
        }
        log.info("Admin {} set stadium {} status to {}", adminUserId, stadiumId, status);
        return buildStadium(stadium);
    }

    // ---- Helpers ----

    /** Which code a stadium status change gets. */
    private static AuditAction statusAction(String oldStatus, String newStatus) {
        return switch (newStatus) {
            case "approved" -> "blocked".equals(oldStatus) ? AuditAction.STADIUM_UNBLOCKED : AuditAction.STADIUM_APPROVED;
            case "rejected" -> AuditAction.STADIUM_REJECTED;
            case "blocked" -> AuditAction.STADIUM_BLOCKED;
            default -> AuditAction.STADIUM_STATUS_CHANGED;
        };
    }

    private void cancelFutureBookings(Stadium stadium, String reason) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String cancelReason = reason == null ? "Stadium blocked" : reason;
        for (Booking booking : bookingRepository.findByStadiumIdAndStartsAtBetween(
                stadium.getId(), now, now.plusYears(5))) {
            if (!"pending".equals(booking.getStatus()) && !"confirmed".equals(booking.getStatus())) {
                continue;
            }
            String oldStatus = booking.getStatus();
            booking.setStatus("cancelled_by_owner");
            booking.setCancelledAt(now);
            booking.setCancellationReason(cancelReason);
            bookingRepository.save(booking);
            // A consequence of the block, not something anyone did to this booking by hand.
            auditService.record(AuditEntry.system(AuditAction.BOOKING_CANCELLED_BY_OWNER)
                    .entity(AuditEntityType.BOOKING, booking.getId(), AuditLabels.booking(booking))
                    .change("status", oldStatus, booking.getStatus())
                    .reason(cancelReason));
            // Blocking a stadium is the platform's doing, so it follows the
            // owner rule: every card payment back in full, whatever the window.
            // A game booking holds none of its teams' money, so the game gives
            // that back instead.
            Long refundedByGame = "game".equals(booking.getSource()) && booking.getGameId() != null
                    ? gameService.cancelGameForBooking(booking.getGameId(), cancelReason)
                    : null;
            if (refundedByGame == null) {
                paymentService.refundAllCardPayments(booking.getId(), cancelReason);
            }
            if (booking.getUser() != null) {
                notify(booking.getUser().getId(), Notification.Type.BOOKING_CANCELLED, "Бронь отменена",
                        "Стадион заблокирован — ваша бронь отменена, возврат средств оформлен.",
                        Notification.ReferenceType.BOOKING, booking.getId());
            }
        }
    }

    private AdminUserResponse buildUser(User user) {
        return adminUserService.toResponse(user);
    }

    private AdminStadiumResponse buildStadium(Stadium stadium) {
        return adminStadiumService.toResponse(stadium);
    }

    private void notify(UUID userId, Notification.Type type, String title, String message,
                        Notification.ReferenceType referenceType, UUID referenceId) {
        try {
            notificationService.notify(userId, type, title, message, referenceType, referenceId);
        } catch (Exception ex) {
            log.warn("Admin notification failed: {}", ex.toString());
        }
    }

    private OffsetDateTime startOfDay(LocalDate date) {
        return date.atStartOfDay(TASHKENT).toOffsetDateTime();
    }
}
