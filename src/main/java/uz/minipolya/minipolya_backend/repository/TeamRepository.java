package uz.minipolya.minipolya_backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uz.minipolya.minipolya_backend.entity.Team;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TeamRepository extends JpaRepository<Team, UUID> {

    List<Team> findByLeaderId(UUID leaderId);

    Optional<Team> findByInviteCode(String inviteCode);

    /**
     * The team, its row locked until the transaction ends: two requests that put one team into
     * a game run one after the other, and the second sees the first's committed game.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(name = RowLock.TIMEOUT_HINT, value = RowLock.TIMEOUT_MS))
    @Query("SELECT t FROM Team t WHERE t.id = :id")
    Optional<Team> findForUpdate(@Param("id") UUID id);

    /** Every team a user leads or belongs to, its leader loaded with it, by name. */
    @Query("""
            SELECT t FROM Team t JOIN FETCH t.leader
            WHERE t.leader.id = :userId
               OR t.id IN (SELECT m.team.id FROM TeamMember m WHERE m.user.id = :userId)
            ORDER BY t.name, t.id
            """)
    List<Team> findAllOfUser(@Param("userId") UUID userId);
}
