package uz.minipolya.minipolya_backend.repository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.service.CardPricing;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Changeset 057: the booking service fee setting (default 5 000 so'm), the fee frozen on
 * bookings and teams, and the rounding step left in place but no longer read.
 */
@DatabaseTest
class ServiceFeeMigrationTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CardPricing cardPricing;

    @Test
    void theSettingsRowCarriesTheBookingFeeAndPricesAreShownAsSet() {
        assertThat(jdbc.queryForObject("SELECT booking_service_fee FROM platform_settings", Long.class))
                .isEqualTo(500_000L);
        assertThat(jdbc.queryForObject("SELECT team_game_platform_fee FROM platform_settings", Long.class))
                .isEqualTo(2_500_000L);
        assertThat(cardPricing.bookingServiceFee()).isEqualTo(500_000L);
        assertThat(cardPricing.playerAmount(15_000_000L)).isEqualTo(15_000_000L);
    }

    @Test
    void theFrozenFeeColumnsExistAndTheRoundingStepIsLeftUnused() {
        assertThat(column("bookings", "service_fee")).isEqualTo(1);
        assertThat(column("game_teams", "service_fee")).isEqualTo(1);
        assertThat(column("platform_settings", "payment_rounding_step")).isEqualTo(1);
    }

    private Integer column(String table, String column) {
        return jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name = ? "
                + "AND column_name = ?", Integer.class, table, column);
    }
}
