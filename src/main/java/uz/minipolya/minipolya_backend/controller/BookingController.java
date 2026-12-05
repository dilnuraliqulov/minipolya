package uz.minipolya.minipolya_backend.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.request.CreateBookingRequest;
import uz.minipolya.minipolya_backend.dto.request.CreateManualBookingRequest;
import uz.minipolya.minipolya_backend.dto.request.PayBookingRequest;
import uz.minipolya.minipolya_backend.dto.request.PayRemainderRequest;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.BookingResponse;
import uz.minipolya.minipolya_backend.dto.response.ManualBookingPriceResponse;
import uz.minipolya.minipolya_backend.dto.response.PageResponse;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.service.PhoneGate;
import uz.minipolya.minipolya_backend.service.BookingService;
import uz.minipolya.minipolya_backend.service.PaymentSettler;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class BookingController {

    private final BookingService bookingService;
    private final PaymentSettler paymentSettler;
    private final PhoneGate phoneGate;

    /**
     * Creates the booking and charges the chosen card. The booking survives a
     * declined card — it stays pending until the hold expires — so the outcome
     * is reported in the message and in {@code paymentStatus} rather than as an
     * error status.
     */
    @PostMapping("/api/bookings")
    public ApiResponse<BookingResponse> create(@AuthenticationPrincipal UUID userId,
                                               @Valid @RequestBody CreateBookingRequest request) {
        phoneGate.require(userId);
        BookingResponse booking = settled(userId, bookingService.createBooking(userId, request));
        return ApiResponse.ok(booking, paymentMessage(booking));
    }

    /**
     * R28: pays a pending booking again (another card after a decline), for the same amount
     * as when it was created. A decline is still 200, with the booking pending and its
     * declineReason; 409 BOOKING_NOT_PENDING / BOOKING_EXPIRED / PAYMENT_IN_PROGRESS.
     */
    @PostMapping("/api/bookings/{id}/pay")
    public ApiResponse<BookingResponse> pay(@AuthenticationPrincipal UUID userId,
                                            @PathVariable UUID id,
                                            @Valid @RequestBody PayBookingRequest request) {
        BookingResponse booking = settled(userId, bookingService.retryPayment(userId, id, request.getCardId()));
        return ApiResponse.ok(booking, paymentMessage(booking));
    }

    /**
     * A payment the provider gave no clear answer about is asked after straight away, here —
     * once the charge's own transaction has committed, never inside it — so the player sees
     * {@code paid} or {@code declined} in seconds. ATMOS answers {@code pay/apply} with
     * "connection problem" for payments it has taken, and waiting for the five-minute
     * reconcile job to notice made every such payment look unpaid meanwhile.
     *
     * <p>When nothing moves the response is the one the charge produced: {@code processing},
     * which the Mini App shows as "being checked" and the job settles later.
     */
    private BookingResponse settled(UUID userId, BookingResponse booking) {
        if (booking.getPaymentState() != BookingResponse.PaymentState.PROCESSING) {
            return booking;
        }
        return paymentSettler.settleBookingNow(booking.getId())
                ? bookingService.getBookingForUser(userId, booking.getId())
                : booking;
    }

    /** The same message for a booking's first payment and a retried one. */
    private static String paymentMessage(BookingResponse booking) {
        return switch (booking.getPaymentStatus()) {
            case PAID -> "Booking confirmed and paid in full";
            case PARTIALLY_PAID -> "Booking confirmed; the remainder is still due";
            case UNPAID -> "Payment failed — the booking is held until it expires; try paying again";
        };
    }

    /**
     * Pays off the rest of a partially paid booking from a saved card, before
     * or after the game. Returns 400 "Already paid" if the owner has already
     * taken that money in cash.
     */
    @PostMapping("/api/bookings/{id}/pay-remainder")
    public ApiResponse<BookingResponse> payRemainder(@AuthenticationPrincipal UUID userId,
                                                     @PathVariable UUID id,
                                                     @Valid @RequestBody PayRemainderRequest request) {
        BookingResponse booking = settled(userId, bookingService.payRemainder(userId, id, request.getCardId()));
        return ApiResponse.ok(booking, booking.getPaymentStatus() == Booking.PaymentStatus.PAID
                ? "Booking paid in full"
                : "Payment failed — the remainder is still due");
    }

    /** R29: {@code when=upcoming} (soonest first) or {@code past} (newest first); absent = all, latest first. */
    @GetMapping("/api/bookings")
    public ApiResponse<PageResponse<BookingResponse>> myBookings(@AuthenticationPrincipal UUID userId,
                                                                 @RequestParam(required = false) String when,
                                                                 @RequestParam(defaultValue = "0") int page,
                                                                 @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(bookingService.getMyBookings(userId, when, page, size));
    }

    @GetMapping("/api/bookings/{id}")
    public ApiResponse<BookingResponse> detail(@AuthenticationPrincipal UUID userId,
                                               @PathVariable UUID id) {
        return ApiResponse.ok(bookingService.getBookingForUser(userId, id));
    }

    @PostMapping("/api/bookings/{id}/cancel")
    public ApiResponse<BookingResponse> cancel(@AuthenticationPrincipal UUID userId,
                                               @PathVariable UUID id,
                                               @RequestParam(required = false) String reason) {
        return ApiResponse.ok(bookingService.cancelByUser(userId, id, reason), "Booking cancelled");
    }

    @PostMapping("/api/owner/stadiums/{stadiumId}/bookings")
    public ApiResponse<BookingResponse> createManual(@AuthenticationPrincipal UUID ownerId,
                                                     @PathVariable UUID stadiumId,
                                                     @Valid @RequestBody CreateManualBookingRequest request) {
        request.setStadiumId(stadiumId); // path is authoritative
        return ApiResponse.ok(bookingService.createManualBooking(request, ownerId), "Manual booking created");
    }

    /** What the walk-in form prefills: the owner's own price for that hour. */
    @GetMapping("/api/owner/stadiums/{stadiumId}/bookings/suggested-price")
    public ApiResponse<ManualBookingPriceResponse> suggestedPrice(
            @AuthenticationPrincipal UUID ownerId,
            @PathVariable UUID stadiumId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startsAt) {
        return ApiResponse.ok(new ManualBookingPriceResponse(
                bookingService.manualBookingPrice(ownerId, stadiumId, startsAt)));
    }

    @GetMapping("/api/owner/stadiums/{stadiumId}/bookings")
    public ApiResponse<PageResponse<BookingResponse>> stadiumBookings(
            @AuthenticationPrincipal UUID ownerId,
            @PathVariable UUID stadiumId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(bookingService.getStadiumBookings(ownerId, stadiumId, from, to, page, size));
    }

    /**
     * R37: the owner took the rest of a booking in cash. Answers the owner's view of the
     * booking; the player's app payment and this are first-come, first-served.
     */
    @PostMapping("/api/owner/bookings/{bookingId}/cash")
    public ApiResponse<BookingResponse> recordCash(@AuthenticationPrincipal UUID ownerId,
                                                   @PathVariable UUID bookingId) {
        return ApiResponse.ok(bookingService.recordCashByOwner(ownerId, bookingId), "Cash recorded");
    }

    /** E5: the owner marks the rest as not paid by the player (no charge, no penalty). */
    @PostMapping("/api/owner/bookings/{bookingId}/not-paid")
    public ApiResponse<BookingResponse> markNotPaid(@AuthenticationPrincipal UUID ownerId,
                                                    @PathVariable UUID bookingId) {
        return ApiResponse.ok(bookingService.markNotPaidByOwner(ownerId, bookingId), "Marked as not paid");
    }

    /**
     * E6: the owner undoes their remainder mark the same Tashkent day; later 409 "Only an
     * admin can change this mark". Undoing "cash received" voids that cash row.
     */
    @DeleteMapping("/api/owner/bookings/{bookingId}/remainder-mark")
    public ApiResponse<BookingResponse> undoRemainderMark(@AuthenticationPrincipal UUID ownerId,
                                                          @PathVariable UUID bookingId) {
        return ApiResponse.ok(bookingService.undoRemainderMarkByOwner(ownerId, bookingId), "Mark undone");
    }

    @DeleteMapping("/api/owner/bookings/{bookingId}")
    public ApiResponse<BookingResponse> cancelByOwner(@AuthenticationPrincipal UUID ownerId,
                                                      @PathVariable UUID bookingId,
                                                      @RequestParam(required = false) String reason) {
        return ApiResponse.ok(bookingService.cancelByOwner(ownerId, bookingId, reason), "Booking cancelled");
    }
}
