package uz.minipolya.minipolya_backend.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.TeamLevel;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface GameRepository extends JpaRepository<Game, UUID>, JpaSpecificationExecutor<Game> {

    List<Game> findByStadiumIdAndStatus(UUID stadiumId, String status);

    long countByStatus(String status);

    List<Game> findByCreatorId(UUID creatorId);

    /** Used by GameTimeoutJob to find games past their start time. */
    List<Game> findByStatusAndStartsAtBefore(String status, OffsetDateTime time);

    /**
     * GameCompletionJob: every {@code confirmed} game whose hour ended before {@code now}
     * becomes {@code completed}, in one conditional statement, and the ids it changed come
     * back. A game cancelled meanwhile is no longer {@code confirmed}, so it is left alone —
     * the job never writes a stale copy of a row over a cancellation.
     */
    @Query(value = """
            UPDATE games SET status = 'completed', updated_at = :now
            WHERE status = 'confirmed' AND ends_at < :now
            RETURNING id
            """, nativeQuery = true)
    List<UUID> completeEndedConfirmedGames(@Param("now") OffsetDateTime now);

    /**
     * Team games that have run out of time to find an opponent. Their cutoff is
     * the 3-hour point, not kick-off: a team arriving later could not get there.
     */
    List<Game> findByStatusAndTypeAndStartsAtBefore(String status, String type, OffsetDateTime time);

    /** Every other game type, which still times out at its start time. */
    List<Game> findByStatusAndTypeNotAndStartsAtBefore(String status, String type, OffsetDateTime time);

    /**
     * E9: the cover photo of each of several stadiums — rows {@code [stadiumId, url]}, each
     * stadium's photos in position order (the first is the cover). One query for a page of
     * challenges.
     */
    @Query("SELECT p.stadium.id, p.url FROM StadiumPhoto p WHERE p.stadium.id IN :ids ORDER BY p.position ASC")
    List<Object[]> findStadiumPhotoUrls(@Param("ids") java.util.Collection<UUID> ids);

    /** Public games discoverable in the app (the "open — find players" listing). */
    List<Game> findByIsPublicTrueAndStatus(String status);

    Page<Game> findByIsPublicTrueAndStatus(String status, Pageable pageable);

    Page<Game> findByStadiumIdAndIsPublicTrueAndStatus(UUID stadiumId, String status, Pageable pageable);

    /**
     * Waiting team games an opponent could still join: before the 3-hour point,
     * not one the viewer's own team is waiting on, and not one another team is
     * half-way through joining (R45: {@code joining}; it is back once that join fails).
     *
     * <p>{@code excludedTeamIds} is never empty — an empty {@code IN (...)} is
     * not valid SQL — so the caller pads it with a sentinel id.
     *
     * <p><b>No parameter here is ever null.</b> A bare {@code :param IS NULL}
     * renders as an untyped {@code ? is null}, and PostgreSQL has nothing to
     * infer a type from in that position: a null timestamp or uuid bind arrives
     * as {@code Oid.UNSPECIFIED} and the statement is rejected outright with
     * {@code 42P18 could not determine data type of parameter}. So each
     * optional filter is switched off by a boolean flag instead, and
     * {@code from}/{@code to} carry a wide-open range rather than nulls. A
     * non-null bind compared against a column is fine — the column gives the
     * type — which is why the remaining comparisons need no casts.
     */
    // The stadium comes with the page (each card shows its name and location): no load per row.
    @EntityGraph(attributePaths = "stadium")
    @Query("""
            SELECT g FROM Game g
            WHERE g.type = 'team_vs_team'
              AND g.status = 'open'
              AND g.startsAt >= :from
              AND g.startsAt < :to
              AND (:anyStadium = TRUE OR g.stadium.id = :stadiumId)
              AND (:anyFormat = TRUE OR g.stadium.format = :format)
              AND NOT EXISTS (
                  SELECT 1 FROM GameTeam t
                  WHERE t.game = g
                    AND t.status = :activeStatus
                    AND t.team.id IN :excludedTeamIds)
              AND NOT EXISTS (
                  SELECT 1 FROM GameTeam j
                  WHERE j.game = g
                    AND j.status = :joiningStatus)
              AND (:anyLevel = TRUE OR EXISTS (
                  SELECT 1 FROM GameTeam w
                  WHERE w.game = g
                    AND w.status = :activeStatus
                    AND w.team.level = :level))
            ORDER BY g.startsAt ASC
            """)
    Page<Game> findChallenges(@Param("from") OffsetDateTime from,
                              @Param("to") OffsetDateTime to,
                              @Param("anyStadium") boolean anyStadium,
                              @Param("stadiumId") UUID stadiumId,
                              @Param("anyFormat") boolean anyFormat,
                              @Param("format") String format,
                              Pageable pageable,
                              @Param("excludedTeamIds") List<UUID> excludedTeamIds,
                              @Param("activeStatus") GameTeam.Status activeStatus,
                              @Param("joiningStatus") GameTeam.Status joiningStatus,
                              @Param("anyLevel") boolean anyLevel,
                              @Param("level") TeamLevel level);

    /**
     * How many team games this team has actually played: games whose hour has started and
     * that went ahead — {@code confirmed}, or {@code completed} once
     * {@code GameCompletionJob} has closed them after their hour. Cancelled games never count.
     */
    @Query("""
            SELECT COUNT(g) FROM Game g
            WHERE g.type = 'team_vs_team'
              AND g.status IN ('confirmed', 'completed')
              AND g.startsAt < :now
              AND EXISTS (
                  SELECT 1 FROM GameTeam t
                  WHERE t.game = g
                    AND t.team.id = :teamId
                    AND t.status = :activeStatus)
            """)
    long countPlayedTeamGames(@Param("teamId") UUID teamId,
                              @Param("now") OffsetDateTime now,
                              @Param("activeStatus") GameTeam.Status activeStatus);

    /**
     * The team's games still ahead of it, soonest first — waiting for an opponent
     * ({@code open}) or confirmed. The caller takes the first; the stadium comes with it,
     * because the card names it.
     */
    @EntityGraph(attributePaths = "stadium")
    @Query("""
            SELECT g FROM Game g
            WHERE g.type = 'team_vs_team'
              AND g.status IN ('open', 'confirmed')
              AND g.startsAt >= :now
              AND EXISTS (
                  SELECT 1 FROM GameTeam t
                  WHERE t.game = g
                    AND t.team.id = :teamId
                    AND t.status = :activeStatus)
            ORDER BY g.startsAt ASC
            """)
    List<Game> findUpcomingTeamGames(@Param("teamId") UUID teamId,
                                     @Param("now") OffsetDateTime now,
                                     @Param("activeStatus") GameTeam.Status activeStatus,
                                     Pageable pageable);

    /** True if either side of any game still references the team (blocks team deletion). */
    boolean existsByTeamAIdOrTeamBId(UUID teamAId, UUID teamBId);

    /** Games the user created or joined (for the "my games" listing). */
    @Query("""
            SELECT g FROM Game g
            WHERE g.creator.id = :userId
               OR g.id IN (SELECT p.game.id FROM GameParticipant p WHERE p.user.id = :userId)
            """)
    Page<Game> findMyGames(@Param("userId") UUID userId, Pageable pageable);

    /** {@code when=upcoming}: the user's games starting at or after {@code now} and still to be played. */
    @Query("""
            SELECT g FROM Game g
            WHERE (g.creator.id = :userId
                   OR g.id IN (SELECT p.game.id FROM GameParticipant p WHERE p.user.id = :userId))
              AND g.startsAt >= :now
              AND g.status <> 'completed' AND g.status NOT LIKE 'cancelled%'
            """)
    Page<Game> findMyUpcomingGames(@Param("userId") UUID userId, @Param("now") OffsetDateTime now,
                                   Pageable pageable);

    /** {@code when=past}: the user's games that started already, or ended (completed or cancelled). */
    @Query("""
            SELECT g FROM Game g
            WHERE (g.creator.id = :userId
                   OR g.id IN (SELECT p.game.id FROM GameParticipant p WHERE p.user.id = :userId))
              AND (g.startsAt < :now OR g.status = 'completed' OR g.status LIKE 'cancelled%')
            """)
    Page<Game> findMyPastGames(@Param("userId") UUID userId, @Param("now") OffsetDateTime now,
                               Pageable pageable);
}
