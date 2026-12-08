package uz.minipolya.minipolya_backend.exception;

import java.util.List;

/**
 * Recognises a violation of the partial unique indexes that allow one live payment per
 * booking and type, per game team and type, and per player's game share (changeset 062).
 * Such a violation means a second payment of the same thing was attempted while the first is
 * on its way or has arrived: answered 409 {@code PAYMENT_IN_PROGRESS}, never a 500.
 */
public final class LivePaymentConflict {

    /** The index names, as changeset 062 creates them. */
    public static final List<String> INDEXES =
            List.of("uq_payments_booking_live", "uq_payments_gameteam_live", "uq_payments_share_live");

    public static final String MESSAGE = "A payment for this is already being processed";

    private LivePaymentConflict() {
    }

    /** Whether this exception, or any cause of it, names one of the live-payment indexes. */
    public static boolean matches(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String message = t.getMessage();
            if (message != null && INDEXES.stream().anyMatch(message::contains)) {
                return true;
            }
        }
        return false;
    }

    /** The 409 a caller answers instead. */
    public static BookingPaymentConflictException conflict() {
        return new BookingPaymentConflictException(BookingPaymentConflictException.IN_PROGRESS, MESSAGE);
    }
}
