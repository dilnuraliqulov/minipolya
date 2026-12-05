--liquibase formatted sql

--changeset minipolya:061-team-members-can-invite
--comment: Team invite links: whether members (not only the leader) may see and share the team's invite link. Only the leader ever renews it. Off by default, so nothing changes for existing teams.
ALTER TABLE teams ADD COLUMN members_can_invite BOOLEAN NOT NULL DEFAULT FALSE;

--changeset minipolya:061-notification-team-member-joined
--comment: The leader is told when someone joins the team through its invite link.
ALTER TABLE notifications DROP CONSTRAINT notifications_type_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_type_check
    CHECK (type IN (
        'booking_confirmed', 'booking_cancelled', 'booking_reminder', 'booking_expired',
        'game_confirmed', 'game_cancelled', 'game_player_joined', 'game_player_left',
        'game_payment_received', 'game_opponent_left', 'review_reply',
        'stadium_approved', 'stadium_rejected',
        'owner_application_status', 'promotion_new', 'team_member_joined'));
