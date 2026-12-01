--liquibase formatted sql

--changeset minipolya:057-booking-service-fee-setting
--comment: The platform's service fee on an ordinary booking (S), tiyin, admin-editable; default 500 000 tiyin = 5 000 so'm. The player pays the owner's price P plus S; S is the platform's split. 0..10 000 000 tiyin (100 000 so'm), whole so'm (checked by the settings service).
ALTER TABLE platform_settings
    ADD COLUMN booking_service_fee BIGINT NOT NULL DEFAULT 500000
        CONSTRAINT chk_platform_settings_booking_service_fee CHECK (booking_service_fee >= 0);

--changeset minipolya:057-booking-service-fee-frozen
--comment: The service fee S in force when the booking was made, frozen on the row (tiyin). NULL on every booking made before this change (they keep their stored amounts) and on manual / game bookings, which carry no booking fee.
ALTER TABLE bookings
    ADD COLUMN service_fee BIGINT
        CONSTRAINT chk_bookings_service_fee CHECK (service_fee IS NULL OR service_fee >= 0);

--changeset minipolya:057-game-team-service-fee-frozen
--comment: The team-game fee F of this team under the service-fee model (no gross-up, no rounding), frozen on the row (tiyin). NULL on teams from before this change, whose join_price / remainder_price were grossed up and rounded and stay as stored.
ALTER TABLE game_teams
    ADD COLUMN service_fee BIGINT
        CONSTRAINT chk_game_teams_service_fee CHECK (service_fee IS NULL OR service_fee >= 0);
