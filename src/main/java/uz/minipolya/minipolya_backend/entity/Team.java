package uz.minipolya.minipolya_backend.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import org.hibernate.annotations.UuidGenerator;
import java.util.UUID;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * A named group of players with exactly one leader. The leader also holds a
 * {@link TeamMember} row (role {@code leader}). A user may belong to many teams.
 * Teams are used by the team_vs_team game flow (step 10).
 */
@Entity
@Table(name = "teams")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Team {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "leader_id", nullable = false)
    private User leader;

    @Column(nullable = false, length = 100)
    private String name;

    /**
     * How seriously the team plays (changeset 054). Required when a team is created and
     * changed afterwards only by the leader, who is audited for it. Null on every team
     * created before levels existed — the apps read that as "not set".
     */
    @Convert(converter = TeamLevel.TeamLevelConverter.class)
    @Column(length = 20)
    private TeamLevel level;

    /**
     * R32: the code in the team's invite link — random, URL-safe, unique. Null until the
     * leader first asks for a link; replaced (old links dead) when the leader renews it.
     * Never in a team response: only the leader gets it, from the invite endpoint.
     */
    @Column(name = "invite_code", length = 32, unique = true)
    private String inviteCode;

    /** Members, not only the leader, may see and share the invite link (changeset 061). */
    @Builder.Default
    @Column(name = "members_can_invite", nullable = false)
    private boolean membersCanInvite = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Builder.Default
    @OneToMany(mappedBy = "team", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<TeamMember> members = new ArrayList<>();

    /** Attaches a member and wires the back-reference so the cascade persists it. */
    public void addMember(TeamMember member) {
        member.setTeam(this);
        this.members.add(member);
    }

    @PrePersist
    void onCreate() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }
}
