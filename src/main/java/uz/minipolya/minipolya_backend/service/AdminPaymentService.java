package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.dto.response.AdminPaymentResponse;
import uz.minipolya.minipolya_backend.dto.response.AdminPaymentSummaryResponse;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.exception.BadRequestException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.mapper.AdminPaymentMapper;
import uz.minipolya.minipolya_backend.repository.AdminPaymentFilter;
import uz.minipolya.minipolya_backend.repository.PaymentRepository;
import uz.minipolya.minipolya_backend.repository.PaymentSpecifications;
import uz.minipolya.minipolya_backend.util.Pagination;
import uz.minipolya.minipolya_backend.util.PaymentNets;
import uz.minipolya.minipolya_backend.util.Revenue;
import uz.minipolya.minipolya_backend.util.TashkentDays;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Every payment and refund, for the admin panel's Toʻlovlar page, and the period summary.
 * The summary is {@link RevenueService}'s — the same figures the overview shows.
 */
@Service
@RequiredArgsConstructor
public class AdminPaymentService {

    private final PaymentRepository paymentRepository;
    private final AdminPaymentMapper adminPaymentMapper;
    private final RevenueService revenueService;
    private final CardPricing cardPricing;

    @Transactional(readOnly = true)
    public Page<AdminPaymentResponse> list(String search, String type, String status, String method,
                                           UUID stadiumId, LocalDate from, LocalDate to, int page, int size) {
        AdminPaymentFilter filter = new AdminPaymentFilter(search,
                parse(type, Payment.PaymentType::fromValue, "Invalid type"),
                statuses(status),
                parse(method, Payment.Method::fromValue, "Invalid method"),
                stadiumId, TashkentDays.range(from, to));
        // Unsorted on purpose: the specification orders (failed refunds first, then newest).
        PageRequest pageable = Pagination.of(page, size, Sort.unsorted());
        int cardFeeBps = cardPricing.cardFeeBps();
        return paymentRepository.findAll(PaymentSpecifications.adminFilter(filter), pageable)
                .map(payment -> toResponse(payment, cardFeeBps));
    }

    @Transactional(readOnly = true)
    public AdminPaymentResponse get(UUID paymentId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        AdminPaymentResponse response = toResponse(payment, cardPricing.cardFeeBps());
        List<Payment> linked = payment.getRefundOfPayment() != null
                ? List.of(payment.getRefundOfPayment())
                : paymentRepository.findByRefundOfPaymentIdOrderByCreatedAtAsc(paymentId);
        response.setLinkedPayments(linked.stream().map(adminPaymentMapper::toLinked).toList());
        return response;
    }

    @Transactional(readOnly = true)
    public AdminPaymentSummaryResponse summary(LocalDate from, LocalDate to) {
        TashkentDays.Range range = TashkentDays.requiredRange(from, to);
        RevenueService.Summary summary = revenueService.between(range.from(), range.to());
        Revenue revenue = summary.revenue();
        return AdminPaymentSummaryResponse.builder()
                .appRevenue(revenue.appRevenue())
                .cardFees(revenue.cardFees())
                .ownerPayouts(revenue.ownerPayouts())
                .platformRevenue(revenue.platformRevenue())
                .refunded(summary.refunded())
                .held(revenueService.heldNow())
                .build();
    }

    private AdminPaymentResponse toResponse(Payment payment, int cardFeeBps) {
        AdminPaymentResponse response = adminPaymentMapper.toResponse(payment);
        PaymentNets nets = payment.getMethod() == Payment.Method.CASH
                ? PaymentNets.ofCash(payment.getAmount())
                : PaymentNets.ofCard(payment.getAmount(), zeroIfNull(payment.getOwnerAmount()),
                        zeroIfNull(payment.getPlatformAmount()), payment.getCardFeeExpected(), cardFeeBps);
        response.setOwnerNet(nets.ownerNet());
        response.setPlatformNet(nets.platformNet());
        response.setAtmosFee(nets.atmosFee());
        // "Taqsimot" per part: what ATMOS takes of the owner's part and of the platform's.
        response.setOwnerAtmosFee(zeroIfNull(payment.getOwnerAmount()) - nets.ownerNet());
        response.setPlatformAtmosFee(zeroIfNull(payment.getPlatformAmount()) - nets.platformNet());
        return response;
    }

    private static long zeroIfNull(Long amount) {
        return amount == null ? 0L : amount;
    }

    /** {@code status}: one, or several comma-separated ({@code held,capture_pending,…}); blank = all. */
    private static java.util.Set<Payment.Status> statuses(String value) {
        if (value == null || value.isBlank()) {
            return java.util.Set.of();
        }
        java.util.Set<Payment.Status> statuses = java.util.EnumSet.noneOf(Payment.Status.class);
        for (String one : value.split(",")) {
            Payment.Status status = parse(one, Payment.Status::fromValue, "Invalid status");
            if (status != null) {
                statuses.add(status);
            }
        }
        return statuses;
    }

    private static <T> T parse(String value, Function<String, T> parser, String message) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return parser.apply(value);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(message);
        }
    }
}
