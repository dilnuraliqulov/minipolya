--liquibase formatted sql

--changeset minipolya:063-user-photo-url
--comment: The user's Telegram profile photo, as the https://t.me/ link Telegram signs into the Mini App's initData. Only the link is kept, never the image; null until Telegram sends one.
ALTER TABLE users ADD COLUMN photo_url VARCHAR(512);
