package uz.minipolya.minipolya_backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uz.minipolya.minipolya_backend.entity.GameParticipant;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface GameParticipantRepository extends JpaRepository<GameParticipant, UUID> {

    List<GameParticipant> findByGameId(UUID gameId);

    Optional<GameParticipant> findByGameIdAndUserId(UUID gameId, UUID userId);

    /**
     * As {@link #findByGameIdAndUserId}, the row locked until the transaction ends, so two
     * payments of one player's share run one after the other.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(name = RowLock.TIMEOUT_HINT, value = RowLock.TIMEOUT_MS))
    @Query("SELECT gp FROM GameParticipant gp WHERE gp.game.id = :gameId AND gp.user.id = :userId")
    Optional<GameParticipant> findForUpdateByGameIdAndUserId(@Param("gameId") UUID gameId,
                                                             @Param("userId") UUID userId);

    List<GameParticipant> findByUserId(UUID userId);

    int countByGameIdAndStatus(UUID gameId, GameParticipant.Status status);

    List<GameParticipant> findByGameIdAndSide(UUID gameId, GameParticipant.Side side);

    /** Everyone in the given games, their user loaded with them — for a detail view. */
    @Query("SELECT p FROM GameParticipant p JOIN FETCH p.user WHERE p.game.id = :gameId ORDER BY p.joinedAt")
    List<GameParticipant> findWithUserByGameId(@Param("gameId") UUID gameId);

    /** {@code [gameId, count]} of participants per game, for a list. */
    @Query("SELECT p.game.id, COUNT(p) FROM GameParticipant p WHERE p.game.id IN :gameIds GROUP BY p.game.id")
    List<Object[]> countByGameIds(@Param("gameIds") Collection<UUID> gameIds);
}
