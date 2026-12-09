--liquibase formatted sql

--changeset minipolya:064-user-avatar
--comment: The profile picture the user picked from the Mini App's fixed set (an id such as 'ball'; the images ship with the Mini App). Null means none was picked: the Telegram photo, or the initials, is shown.
ALTER TABLE users ADD COLUMN avatar VARCHAR(32);
