package uz.minipolya.minipolya_backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.GameTeam;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface GameTeamRepository extends JpaRepository<GameTeam, UUID> {

    /** The teams currently in a game — one while it waits, two once it is confirmed. */
    List<GameTeam> findByGameIdAndStatus(UUID gameId, GameTeam.Status status);

    Optional<GameTeam> findByGameIdAndSideAndStatus(UUID gameId, GameParticipant.Side side, GameTeam.Status status);

    /** Includes teams that have left, whose payments still belong to the game. */
    List<GameTeam> findByGameId(UUID gameId);

    Optional<GameTeam> findByGameIdAndLeaderIdAndStatus(UUID gameId, UUID leaderId, GameTeam.Status status);

    /**
     * As {@link #findByGameIdAndLeaderIdAndStatus}, the row locked until the transaction ends, so
     * two payments of one team's remainder run one after the other. Call it before anything else
     * loads the team in the transaction: a lock query on an entity already loaded answers with
     * the copy already in memory.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(name = RowLock.TIMEOUT_HINT, value = RowLock.TIMEOUT_MS))
    @Query("SELECT gt FROM GameTeam gt WHERE gt.game.id = :gameId AND gt.leader.id = :leaderId AND gt.status = :status")
    Optional<GameTeam> findForUpdateByGameIdAndLeaderIdAndStatus(@Param("gameId") UUID gameId,
                                                                 @Param("leaderId") UUID leaderId,
                                                                 @Param("status") GameTeam.Status status);

    List<GameTeam> findByGameIdInAndStatus(List<UUID> gameIds, GameTeam.Status status);

    /** The teams currently in the given games, each team loaded with it — for a list. */
    @Query("SELECT gt FROM GameTeam gt JOIN FETCH gt.team WHERE gt.game.id IN :gameIds AND gt.status = :status")
    List<GameTeam> findWithTeamByGameIdInAndStatus(@Param("gameIds") Collection<UUID> gameIds,
                                                   @Param("status") GameTeam.Status status);

    /** Joins that started before {@code before} and never finished, for the reconcile job. */
    List<GameTeam> findByStatusAndJoinedAtBefore(GameTeam.Status status, java.time.OffsetDateTime before);

    /**
     * Whether the team is already on (or joining) a live team game — waiting or confirmed —
     * whose hour overlaps {@code [startsAt, endsAt)}. Read under the team's row lock
     * ({@link TeamRepository#findForUpdate}), so a parallel request sees the first one's game.
     */
    @Query("""
            SELECT count(gt) > 0 FROM GameTeam gt
            WHERE gt.team.id = :teamId
              AND gt.status IN :teamStatuses
              AND gt.game.status IN ('open', 'confirmed')
              AND gt.game.startsAt < :endsAt
              AND gt.game.endsAt > :startsAt
            """)
    boolean teamPlaysBetween(@Param("teamId") UUID teamId,
                             @Param("teamStatuses") Collection<GameTeam.Status> teamStatuses,
                             @Param("startsAt") java.time.OffsetDateTime startsAt,
                             @Param("endsAt") java.time.OffsetDateTime endsAt);

    /** The row locked, so two drivers of one join take its steps one at a time. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(name = RowLock.TIMEOUT_HINT, value = RowLock.TIMEOUT_MS))
    @Query("SELECT gt FROM GameTeam gt WHERE gt.id = :id")
    Optional<GameTeam> findForUpdate(@Param("id") UUID id);
}
