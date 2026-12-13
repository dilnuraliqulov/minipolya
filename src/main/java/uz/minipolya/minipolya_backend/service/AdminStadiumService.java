package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditChange;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.audit.AuditEntry;
import uz.minipolya.minipolya_backend.audit.AuditLabels;
import uz.minipolya.minipolya_backend.dto.request.AdminStadiumBookingTermsRequest;
import uz.minipolya.minipolya_backend.dto.request.AdminStadiumHoursRequest;
import uz.minipolya.minipolya_backend.dto.response.AdminStadiumDetailResponse;
import uz.minipolya.minipolya_backend.dto.response.AdminStadiumResponse;
import uz.minipolya.minipolya_backend.dto.response.StadiumDetailResponse;
import uz.minipolya.minipolya_backend.entity.AuditLog;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.StadiumPhoto;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.AdminStadiumMapper;
import uz.minipolya.minipolya_backend.repository.AuditLogRepository;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.ReviewRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;
import uz.minipolya.minipolya_backend.repository.StadiumSpecifications;
import uz.minipolya.minipolya_backend.util.Districts;
import uz.minipolya.minipolya_backend.util.Pagination;
import uz.minipolya.minipolya_backend.util.Revenue;
import uz.minipolya.minipolya_backend.util.WeeklyHours;
import uz.minipolya.minipolya_backend.util.WeeklyHoursRules;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Stadiums for the admin panel, in every status. A list page costs a fixed handful of
 * queries — the stadiums with owner and amenities, the count, then ratings, booking
 * counts, revenue and photos for the whole page at once.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminStadiumService {

    private static final List<String> COUNTED_STATUSES = List.of("confirmed", "completed");
    private static final Set<String> FORMATS = Set.of("5x5", "6x6", "7x7", "9x9", "11x11");
    private static final String APPROVED = "approved";
    /** A week: the longest cancellation window an admin can set. */
    public static final int MAX_CANCELLATION_HOURS = 168;
    private static final List<String> STATUS_ACTIONS = List.of(
            AuditAction.STADIUM_APPROVED.name(), AuditAction.STADIUM_REJECTED.name(),
            AuditAction.STADIUM_BLOCKED.name(), AuditAction.STADIUM_UNBLOCKED.name(),
            AuditAction.STADIUM_STATUS_CHANGED.name());

    private final StadiumRepository stadiumRepository;
    private final ReviewRepository reviewRepository;
    private final BookingRepository bookingRepository;
    private final RevenueService revenueService;
    private final StadiumService stadiumService;
    private final PricingService pricingService;
    private final AdminStadiumMapper adminStadiumMapper;
    private final CardPricing cardPricing;
    private final OwnerLegalDetailsService ownerLegalDetailsService;
    private final AuditLogRepository auditLogRepository;
    private final AuditLogResponseFactory auditLogResponseFactory;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public Page<AdminStadiumResponse> list(String status, String search, String district, String format,
                                           UUID ownerId, int page, int size) {
        String validDistrict = Districts.require(district);
        String validFormat = requireFormat(format);
        Pageable pageable = Pagination.of(page, size,
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        Page<Stadium> stadiums = stadiumRepository.findAll(
                StadiumSpecifications.adminFilter(status, search, validDistrict, validFormat, ownerId), pageable);
        List<AdminStadiumResponse> rows = toResponses(stadiums.getContent());
        Map<UUID, AdminStadiumResponse> byId = rows.stream()
                .collect(Collectors.toMap(AdminStadiumResponse::getId, r -> r));
        return stadiums.map(stadium -> byId.get(stadium.getId()));
    }

    /** One stadium as the list shows it — what a status change answers with. */
    @Transactional(readOnly = true)
    public AdminStadiumResponse toResponse(Stadium stadium) {
        return toResponses(List.of(stadium)).get(0);
    }

    @Transactional(readOnly = true)
    public AdminStadiumDetailResponse get(UUID stadiumId) {
        StadiumDetailResponse detail = stadiumService.getAdminDetail(stadiumId);
        Stadium stadium = stadiumRepository.findById(stadiumId)
                .orElseThrow(() -> new ResourceNotFoundException("Stadium not found"));
        AdminStadiumResponse row = toResponse(stadium);
        return AdminStadiumDetailResponse.builder()
                .stadium(detail)
                .photoUrl(row.getPhotoUrl())
                .ownerContractStatus(row.getOwnerContractStatus())
                .ownerPayoutReady(row.getOwnerPayoutReady())
                .cancellationHours(stadium.getCancellationHours())
                .averageRating(row.getAverageRating())
                .reviewCount(row.getReviewCount())
                .totalBookings(row.getTotalBookings())
                .totalRevenue(row.getTotalRevenue())
                .pricingRules(pricingService.listForAdmin(stadiumId))
                .build();
    }

    /**
     * D3: the deposit and the cancellation window, agreed with the owner by phone. Any status.
     * {@code minBookingAmount} null is the platform default ({@code default_min_booking_amount}, T2),
     * else more than both service fees (S and F), at least
     * {@link Stadium#MIN_BOOKING_AMOUNT_FLOOR} and at most the hour's price; {@code cancellationHours}
     * 0–{@value #MAX_CANCELLATION_HOURS}. Audited {@code STADIUM_BOOKING_TERMS_CHANGED} with old → new,
     * nothing when nothing changed. Answers the admin detail, as {@link #get} does.
     */
    @Transactional
    public AdminStadiumDetailResponse updateBookingTerms(UUID stadiumId, AdminStadiumBookingTermsRequest request,
                                                         UUID adminUserId) {
        Stadium stadium = stadiumRepository.findForUpdate(stadiumId)
                .orElseThrow(() -> new ResourceNotFoundException("Stadium not found"));
        Long minimum = request.getMinBookingAmount();
        Integer hours = request.getCancellationHours();
        if (minimum != null && minimum < Stadium.MIN_BOOKING_AMOUNT_FLOOR) {
            throw new BadRequestException("minBookingAmount must be at least "
                    + Stadium.MIN_BOOKING_AMOUNT_FLOOR + " tiyin (500 so'm)");
        }
        if (minimum != null && stadium.getPricePerHour() != null && minimum > stadium.getPricePerHour()) {
            throw new BadRequestException("minBookingAmount must not be more than pricePerHour");
        }
        // The minimum includes the platform's fee (S on a booking, F per team), so a minimum at
        // or below a fee would leave the owner nothing now: it must be above both fees in force.
        // (A later fee change may still overtake it; the option is then hidden until it is raised.)
        long highestFee = Math.max(cardPricing.teamGameFee(), cardPricing.bookingServiceFee());
        if (minimum != null && minimum <= highestFee) {
            throw new BadRequestException("minBookingAmount must be more than the service fees ("
                    + uz.minipolya.minipolya_backend.util.Soum.of(highestFee) + ")");
        }
        if (hours == null) {
            throw new BadRequestException("cancellationHours is required");
        }
        if (hours < 0 || hours > MAX_CANCELLATION_HOURS) {
            throw new BadRequestException("cancellationHours must be between 0 and " + MAX_CANCELLATION_HOURS);
        }
        AuditEntry entry = AuditEntry.admin(adminUserId, AuditAction.STADIUM_BOOKING_TERMS_CHANGED)
                .entity(AuditEntityType.STADIUM, stadium.getId(), AuditLabels.stadium(stadium))
                .change("minBookingAmount", stadium.getMinBookingAmount(), minimum)
                .change("cancellationHours", stadium.getCancellationHours(), hours);
        stadium.setMinBookingAmount(minimum);
        stadium.setCancellationHours(hours);
        stadiumRepository.saveAndFlush(stadium);
        if (!entry.getChanges().isEmpty()) {
            auditService.record(entry);
        }
        log.info("Admin {} set booking terms of stadium {}: minBookingAmount={} cancellationHours={}",
                adminUserId, stadiumId, minimum, hours);
        return get(stadiumId);
    }

    /**
     * The admin edits a stadium's weekly opening schedule, in any status, agreed with the
     * owner. The whole week is sent each time and checked by the same {@code WeeklyHoursRules}
     * the owner's create and update use. Audited {@code STADIUM_HOURS_CHANGED}.
     */
    @Transactional
    public AdminStadiumDetailResponse updateHours(UUID stadiumId, AdminStadiumHoursRequest request,
                                                  UUID adminUserId) {
        Stadium stadium = stadiumRepository.findForUpdate(stadiumId)
                .orElseThrow(() -> new ResourceNotFoundException("Stadium not found"));
        WeeklyHours schedule = WeeklyHoursRules.require(request.getHours());

        String before = WeeklyHoursRules.describe(stadium.weeklyHours());
        stadium.setWeeklyHours(schedule);
        stadiumRepository.saveAndFlush(stadium);

        AuditEntry entry = AuditEntry.admin(adminUserId, AuditAction.STADIUM_HOURS_CHANGED)
                .entity(AuditEntityType.STADIUM, stadium.getId(), AuditLabels.stadium(stadium))
                .change("hours", before, WeeklyHoursRules.describe(schedule));
        if (!entry.getChanges().isEmpty()) {
            auditService.record(entry);
        }
        log.info("Admin {} set the opening hours of stadium {}", adminUserId, stadiumId);
        return get(stadiumId);
    }

    /**
     * How many stadiums were approved at {@code when}: those approved now, less every status
     * change into approved since, plus every change out of it — read from the {@code status}
     * change each stadium status action records (old and new value). Audit rows from
     * before changeset 029 carry no such change and are not counted.
     */
    @Transactional(readOnly = true)
    public long approvedCountAt(OffsetDateTime when) {
        long approvedSince = 0;
        for (AuditLog entry : auditLogRepository.findByEntityTypeAndActionInAndCreatedAtAfter(
                AuditEntityType.STADIUM, STATUS_ACTIONS, when)) {
            for (AuditChange change : auditLogResponseFactory.changes(entry)) {
                if (!"status".equals(change.field())) {
                    continue;
                }
                boolean was = APPROVED.equals(change.oldValue());
                boolean is = APPROVED.equals(change.newValue());
                approvedSince += is == was ? 0 : (is ? 1 : -1);
            }
        }
        return stadiumRepository.countByStatus(APPROVED) - approvedSince;
    }

    private List<AdminStadiumResponse> toResponses(List<Stadium> stadiums) {
        if (stadiums.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = stadiums.stream().map(Stadium::getId).toList();
        Map<UUID, Object[]> ratings = reviewRepository.ratingsByStadiumIds(ids).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> row));
        Map<UUID, Long> bookings = bookingRepository.countByStadiumIdsAndStatusIn(ids, COUNTED_STATUSES).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (Long) row[1]));
        Map<UUID, Revenue> revenue = revenueService.totalByStadium(ids);
        Map<UUID, String> firstPhoto = stadiumRepository.findPhotosByStadiumIds(ids).stream()
                .collect(Collectors.toMap(p -> p.getStadium().getId(), StadiumPhoto::getUrl, (first, later) -> first));
        CardPricing pricing = cardPricing.snapshot();
        Map<UUID, OwnerLegalDetails> legal = ownerLegalDetailsService.detailsOf(
                stadiums.stream().map(s -> s.getOwner().getId()).collect(Collectors.toSet()));

        return stadiums.stream().map(stadium -> {
            AdminStadiumResponse response = adminStadiumMapper.toResponse(stadium);
            Object[] rating = ratings.get(stadium.getId());
            response.setAverageRating(rating == null || rating[1] == null ? 0.0 : ((Number) rating[1]).doubleValue());
            response.setReviewCount(rating == null ? 0 : ((Number) rating[2]).intValue());
            response.setTotalBookings(bookings.getOrDefault(stadium.getId(), 0L).intValue());
            response.setTotalRevenue(revenue.getOrDefault(stadium.getId(), Revenue.ZERO).appRevenue());
            response.setPhotoUrl(firstPhoto.get(stadium.getId()));
            OwnerLegalDetails ownerDetails = legal.get(stadium.getOwner().getId());
            response.setOwnerContractStatus(ownerDetails == null
                    ? OwnerLegalDetails.ContractStatus.NONE : ownerDetails.getAtmosContractStatus());
            response.setOwnerPayoutReady(ownerDetails != null && ownerDetails.canReceivePayouts());
            if (stadium.getPricePerHour() != null) {
                long playerPrice = pricing.playerAmount(stadium.getPricePerHour());
                response.setPlayerPrice(playerPrice);
                response.setOwnerReceives(pricing.ownerReceives(playerPrice));
                response.setAtmosFee(playerPrice - response.getOwnerReceives());
            }
            return response;
        }).toList();
    }

    private static String requireFormat(String format) {
        if (format == null || format.isBlank()) {
            return null;
        }
        if (!FORMATS.contains(format)) {
            throw new BadRequestException("Invalid format");
        }
        return format;
    }
}
