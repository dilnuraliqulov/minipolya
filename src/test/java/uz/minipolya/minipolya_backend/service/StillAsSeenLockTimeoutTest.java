package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.PaymentRepository;
import uz.minipolya.minipolya_backend.repository.RowLock;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code PaymentService.stillAsSeen} locks with a native {@code FOR UPDATE}, which takes no
 * query hint: it sets {@code lock_timeout} around it itself. Held elsewhere, it gives up after
 * {@link RowLock#TIMEOUT_MS}; granted, it puts the transaction's previous timeout back.
 */
@DatabaseTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StillAsSeenLockTimeoutTest {

    @Autowired
    private TestData data;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private User owner;
    private User player;
    private Stadium stadium;

    @Test
    void theNativeLockGivesUpAfterTheTimeoutAndOtherwiseRestoresTheSetting() throws Exception {
        owner = data.owner("Lock Owner");
        player = data.user("Lock Player");
        stadium = data.stadium(owner, "Lock Arena " + UUID.randomUUID().toString().substring(0, 6));
        Booking booking = data.booking(stadium, player, LocalDate.now(ZoneId.of("Asia/Tashkent")).plusDays(9)
                .atTime(10, 0).atZone(ZoneId.of("Asia/Tashkent")).toOffsetDateTime(), "confirmed");
        Payment payment = data.cardPayment(booking, 1_000_000L, 1_000_000L, 0L, 0L, Payment.Status.PAID);

        // Granted at once: the answer is right and the transaction's own timeout is back to none.
        String after = new TransactionTemplate(transactionManager).execute(status -> {
            assertThat(paymentService.stillAsSeen(payment)).isTrue();
            return payments.currentLockTimeout();
        });
        assertThat(after).isEqualTo("0");

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    jdbc.queryForList("SELECT id FROM payments WHERE id = ? FOR UPDATE", payment.getId());
                    locked.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
        try {
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            long started = System.nanoTime();

            assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> paymentService.stillAsSeen(payment)))
                    .isInstanceOf(PessimisticLockingFailureException.class);

            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            assertThat(waited).isBetween(Duration.ofMillis(Long.parseLong(RowLock.TIMEOUT_MS) - 500),
                    Duration.ofMillis(Long.parseLong(RowLock.TIMEOUT_MS) + 3_000));
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }
    }

    @AfterEach
    void removeWhatWasCommitted() {
        if (stadium != null) {
            jdbc.update("DELETE FROM payments WHERE booking_id IN (SELECT id FROM bookings WHERE stadium_id = ?)",
                    stadium.getId());
            jdbc.update("DELETE FROM bookings WHERE stadium_id = ?", stadium.getId());
            jdbc.update("DELETE FROM audit_log WHERE entity_id = ?", stadium.getId());
            jdbc.update("DELETE FROM stadiums WHERE id = ?", stadium.getId());
        }
        for (User user : new User[]{player, owner}) {
            if (user != null) {
                jdbc.update("DELETE FROM audit_log WHERE user_id = ? OR entity_id = ?", user.getId(), user.getId());
                jdbc.update("DELETE FROM owner_legal_details WHERE user_id = ?", user.getId());
                jdbc.update("DELETE FROM users WHERE id = ?", user.getId());
            }
        }
    }
}
