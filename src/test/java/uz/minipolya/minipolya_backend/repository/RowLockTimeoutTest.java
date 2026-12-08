package uz.minipolya.minipolya_backend.repository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uz.minipolya.minipolya_backend.entity.Team;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A row-lock query gives up after {@link RowLock#TIMEOUT_MS} instead of waiting for as long as
 * another transaction holds the row — so a queue of requests on one row cannot hold the pool's
 * connections indefinitely. Real transactions, so outside the rolled-back test transaction.
 */
@DatabaseTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RowLockTimeoutTest {

    @Autowired
    private TestData data;
    @Autowired
    private TeamRepository teams;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private User leader;
    private UUID teamId;

    @Test
    void aLockQueryGivesUpAfterTheTimeoutWithAPessimisticLockingFailure() throws Exception {
        leader = data.user("Row Lock Leader");
        Team team = data.team(leader, "Row Lock " + UUID.randomUUID().toString().substring(0, 6));
        teamId = team.getId();

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    jdbc.queryForList("SELECT id FROM teams WHERE id = ? FOR UPDATE", teamId);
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
                    .executeWithoutResult(status -> teams.findForUpdate(teamId)))
                    .isInstanceOf(PessimisticLockingFailureException.class);

            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            assertThat(waited).isBetween(Duration.ofMillis(Long.parseLong(RowLock.TIMEOUT_MS) - 500),
                    Duration.ofMillis(Long.parseLong(RowLock.TIMEOUT_MS) + 3_000));
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }

        // The timeout is the statement's own (SET LOCAL): the connection goes back to the pool
        // without it, so an ordinary lock afterwards still waits and succeeds.
        String afterwards = new TransactionTemplate(transactionManager)
                .execute(status -> jdbc.queryForObject("SELECT current_setting('lock_timeout')", String.class));
        assertThat(afterwards).isEqualTo("0");
    }

    @AfterEach
    void removeWhatWasCommitted() {
        if (teamId != null) {
            jdbc.update("DELETE FROM audit_log WHERE entity_id = ?", teamId);
            jdbc.update("DELETE FROM teams WHERE id = ?", teamId);
        }
        if (leader != null) {
            jdbc.update("DELETE FROM audit_log WHERE user_id = ? OR entity_id = ?", leader.getId(), leader.getId());
            jdbc.update("DELETE FROM users WHERE id = ?", leader.getId());
        }
    }
}
