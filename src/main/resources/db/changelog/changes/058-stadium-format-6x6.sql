--liquibase formatted sql

--changeset minipolya:058-stadium-format-6x6
--comment: Pitches come as 5x5, 6x6, 7x7 or 11x11. 6x6 is new; 9x9 is no longer offered for a new pitch but stays allowed so existing rows keep their value.
ALTER TABLE stadiums DROP CONSTRAINT IF EXISTS stadiums_format_check;
ALTER TABLE stadiums
    ADD CONSTRAINT stadiums_format_check CHECK (format IN ('5x5', '6x6', '7x7', '9x9', '11x11'));
