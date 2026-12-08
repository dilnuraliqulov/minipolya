package uz.minipolya.minipolya_backend.repository;

/**
 * How long a row-lock query ({@code @Lock(PESSIMISTIC_WRITE)}) waits for a row another
 * transaction holds before it gives up. Hibernate applies it on PostgreSQL as
 * {@code SET LOCAL lock_timeout}. Without it, a burst of requests queued on one row (ten taps on
 * "Pay") each holds a pooled connection while it waits, and the request holding the lock can be
 * left without one. A request that gives up is answered 409 (see {@code GlobalExceptionHandler}),
 * never 500.
 *
 * <p>Use it on every locking query:
 * {@code @QueryHints(@QueryHint(name = RowLock.TIMEOUT_HINT, value = RowLock.TIMEOUT_MS))}.
 */
public final class RowLock {

    /** The Jakarta Persistence hint. */
    public static final String TIMEOUT_HINT = "jakarta.persistence.lock.timeout";

    /** Five seconds: far longer than any payment step holds a row, far shorter than the pool's wait. */
    public static final String TIMEOUT_MS = "5000";

    private RowLock() {
    }
}
