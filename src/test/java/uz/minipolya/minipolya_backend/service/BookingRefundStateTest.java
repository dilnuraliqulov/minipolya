package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.dto.response.BookingResponse;
import uz.minipolya.minipolya_backend.dto.response.BookingResponse.RefundState;
import uz.minipolya.minipolya_backend.entity.Payment;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code refundState} / {@code refundTotal} on a booking: where the money given back stands,
 * read from the booking's own payment rows.
 */
class BookingRefundStateTest {

    private final List<Payment> payments = new ArrayList<>();

    private Payment add(Payment.Status status, Payment.PaymentType type, long amount) {
        Payment p = Payment.builder().id(UUID.randomUUID()).status(status).paymentType(type)
                .method(Payment.Method.CARD).amount(amount).build();
        payments.add(p);
        return p;
    }

    private BookingResponse response() {
        BookingResponse response = new BookingResponse();
        BookingResponseFactory.setRefund(response, payments);
        return response;
    }

    @Test
    void nothingGivenBackLeavesBothOut() {
        add(Payment.Status.PAID, Payment.PaymentType.BOOKING, 5_000_000L);
        assertThat(response().getRefundState()).isNull();
        assertThat(response().getRefundTotal()).isNull();
    }

    @Test
    void aRefundRowIsRefunded() {
        add(Payment.Status.REFUNDED, Payment.PaymentType.BOOKING, 5_000_000L);
        add(Payment.Status.REFUNDED, Payment.PaymentType.REFUND, -5_000_000L);
        assertThat(response().getRefundState()).isEqualTo(RefundState.REFUNDED);
        assertThat(response().getRefundTotal()).isEqualTo(5_000_000L);
    }

    @Test
    void aReturnStillPendingIsInProgress() {
        add(Payment.Status.RETURN_PENDING, Payment.PaymentType.BOOKING, 5_000_000L);
        assertThat(response().getRefundState()).isEqualTo(RefundState.IN_PROGRESS);
        assertThat(response().getRefundTotal()).isEqualTo(5_000_000L);
    }

    @Test
    void aDeclinedRefundIsFailedAndOutranksTheRest() {
        add(Payment.Status.REFUNDED, Payment.PaymentType.BOOKING, 5_000_000L);
        add(Payment.Status.REFUNDED, Payment.PaymentType.REFUND, -5_000_000L);
        add(Payment.Status.REFUND_FAILED, Payment.PaymentType.REMAINDER, 10_000_000L);
        add(Payment.Status.FAILED, Payment.PaymentType.REFUND, -10_000_000L);
        assertThat(response().getRefundState()).isEqualTo(RefundState.FAILED);
        assertThat(response().getRefundTotal()).isEqualTo(15_000_000L);
    }
}
