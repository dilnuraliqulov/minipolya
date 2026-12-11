--liquibase formatted sql

--changeset minipolya:065-user-avatar-corner-flag
--comment: The Mini App's 'armband-amber' picture was replaced by 'corner-flag'; a user who had picked it goes back to the Telegram photo.
UPDATE users SET avatar = NULL WHERE avatar = 'armband-amber';
