package uz.minipolya.minipolya_backend.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Team;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.service.CardPricing;
import uz.minipolya.minipolya_backend.service.StadiumPhotoStorage;
import uz.minipolya.minipolya_backend.telegram.BookingNotices.Ended;
import uz.minipolya.minipolya_backend.telegram.BookingNotices.Notice;
import uz.minipolya.minipolya_backend.util.CancellationPolicy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BookingNoticesTest {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final UUID BOOKING_ID = UUID.fromString("0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b");
    private static final UUID STADIUM_ID = UUID.fromString("0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5c");
    /** A Thursday, far enough ahead that the free-cancellation deadline is still to come. */
    private static final LocalDate DAY = LocalDate.of(2030, 12, 5);

    private BookingNotices notices;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getBot().setMiniappUrl("https://app.test");
        notices = new BookingNotices(new BotTexts(), CardPricing.withDefaults(), new CancellationPolicy(),
                mock(StadiumPhotoStorage.class), properties);
    }

    private static Booking booking(int hour) {
        OffsetDateTime start = DAY.atTime(hour % 24, 0).atZone(TASHKENT).toOffsetDateTime();
        Stadium stadium = Stadium.builder().id(STADIUM_ID).name("Arena <Sport> & Co").district("Yunusobod")
                .latitude(new BigDecimal("41.3601")).longitude(new BigDecimal("69.2850"))
                .cancellationHours(24).build();
        return Booking.builder().id(BOOKING_ID).status("confirmed").stadium(stadium)
                .user(User.builder().id(UUID.randomUUID()).name("Player").build())
                .startsAt(start).endsAt(start.plusHours(1))
                .price(15_000_000L).serviceFee(500_000L).cardPrice(15_500_000L).paidAmount(5_000_000L)
                .build();
    }

    @Test
    void theConfirmationSaysWhereWhenAndTheMoneyInTheUsersLanguage() {
        Notice uz = notices.confirmed(booking(20)).apply("uz");

        assertThat(uz.title()).isEqualTo("Bron tasdiqlandi");
        assertThat(uz.html())
                .startsWith("✅ <b>Broningiz muvaffaqiyatli tasdiqlandi!</b>\n\n"
                        + "🏟 <b>Arena &lt;Sport&gt; &amp; Co</b>\n"
                        + "📍 Yunusobod\n\n"
                        + "📅 5-dekabr, payshanba\n"
                        + "🕔 20:00–21:00\n\n"
                        + "💳 <b>Toʻlov maʼlumotlari</b>\n"
                        + "• Toʻlangan: <b>50 000 soʻm</b>\n"
                        + "• Qolgan toʻlov: <b>105 000 soʻm</b>\n"
                        + "• Jami: 155 000 soʻm\n\n"
                        + "Qolgan summani maydonga kelganingizda naqd yoki hoziroq ilovada toʻlashingiz mumkin.\n\n")
                .contains("gacha bepul bekor qilishingiz mumkin");
        assertThat(uz.replyMarkup().toString())
                .contains("https://app.test?startapp=booking_" + BOOKING_ID)
                .contains("https://yandex.uz/maps/?pt=69.285,41.3601&z=17&l=map")
                .contains("💳 Qolganini toʻlash");

        Notice ru = notices.confirmed(booking(20)).apply("ru");
        assertThat(ru.html()).startsWith("✅ <b>Ваша бронь подтверждена!</b>").contains("📅 5 декабря, четверг")
                .contains("• Осталось: <b>105 000 сум</b>");
        assertThat(notices.confirmed(booking(20)).apply("en").html()).contains("📅 Thursday, 5 December")
                .contains("• Total: 155 000 soʻm");
    }

    @Test
    void aConfirmationPaidInFullHasNoRestAndNoDistrictLineWithoutADistrict() {
        Booking paid = booking(20);
        paid.setPaidAmount(paid.getCardPrice());
        paid.getStadium().setDistrict(null);

        String html = notices.confirmed(paid).apply("uz").html();
        assertThat(html)
                .contains("🏟 <b>Arena &lt;Sport&gt; &amp; Co</b>\n\n📅")
                .contains("• Toʻlangan: <b>155 000 soʻm</b>\n• Jami: 155 000 soʻm")
                .doesNotContain("📍")
                .doesNotContain("Qolgan");
    }

    @Test
    void theInAppCopyIsPlainText() {
        Notice notice = notices.confirmed(booking(20)).apply("uz");
        assertThat(notice.plainText()).doesNotContain("<b>").contains("Arena <Sport> & Co");
    }

    @Test
    void moneyIsWholeSomGroupedByThousands() {
        assertThat(notices.money("uz", 15_500_000L)).isEqualTo("155 000 soʻm");
        assertThat(notices.money("ru", 5_000_000L)).isEqualTo("50 000 сум");
    }

    @Test
    void theReminderNamesTheTashkentClockTime() {
        Notice booker = notices.reminder(booking(1), true).apply("uz");
        assertThat(booker.html()).startsWith("⏰ <b>Bugun 01:00 da oʻyin!</b>").contains("naqd olib keling");

        Notice player = notices.reminder(booking(1), false).apply("uz");
        assertThat(player.html()).doesNotContain("olib keling");
        assertThat(player.replyMarkup().toString()).doesNotContain("Qolganini toʻlash");
    }

    @Test
    void aCancellationSaysWhatComesBack() {
        assertThat(notices.cancelledByUser(booking(20), true, 5_000_000L, 5_000_000L).apply("uz").html())
                .contains("💳 <b>Toʻlov boʻyicha maʼlumot</b>\n\n<b>50 000 soʻm</b> kartangizga qaytariladi.");
        assertThat(notices.cancelledByUser(booking(20), false, 0L, 5_000_000L).apply("uz").html())
                .isEqualTo("❌ <b>Bron bekor qilindi</b>\n\n"
                        + "🏟 <b>Arena &lt;Sport&gt; &amp; Co</b>\n"
                        + "📍 Yunusobod\n\n"
                        + "📅 5-dekabr, payshanba\n"
                        + "🕔 20:00–21:00\n\n"
                        + "💳 <b>Toʻlov boʻyicha maʼlumot</b>\n\n"
                        + "Bron oʻyin boshlanishiga 24 soatdan kam vaqt qolganda bekor qilingani sababli, "
                        + "amalga oshirilgan 50 000 soʻmlik toʻlov qaytarilmaydi.\n\n"
                        + "Ushbu qoida barcha bronlar uchun bir xil tartibda amal qiladi.");
        assertThat(notices.cancelledByUser(booking(20), true, 0L, 0L).apply("uz").html())
                .doesNotContain("qaytari");
        assertThat(notices.cancelledByUser(booking(20), true, 0L, 0L).apply("uz").replyMarkup().toString())
                .contains("startapp=stadium_" + STADIUM_ID);
    }

    @Test
    void aCancellationInTimeWithTheRefundNotYetThroughIsNeverToldTheMoneyIsKept() {
        // In time, but the provider has not given the money back yet (refused, or still
        // settling): the refund is due, so the late-cancellation text must not appear.
        String html = notices.cancelledByUser(booking(20), true, 0L, 5_000_000L).apply("uz").html();
        assertThat(html)
                .contains("💳 <b>Toʻlov boʻyicha maʼlumot</b>\n\n"
                        + "Bron oʻz vaqtida bekor qilingani uchun toʻlovingiz toʻliq qaytariladi.")
                .doesNotContain("qaytarilmaydi")
                .doesNotContain("soatdan kam");
        assertThat(notices.cancelledByUser(booking(20), true, 0L, 5_000_000L).apply("ru").html())
                .contains("Бронь отменена вовремя");
        assertThat(notices.cancelledByUser(booking(20), true, 0L, 5_000_000L).apply("en").html())
                .contains("cancelled in time");
    }

    @Test
    void theOwnerCancellingSaysSorry() {
        Notice notice = notices.cancelledByOwner(booking(20), 15_500_000L).apply("uz");
        assertThat(notice.html())
                .startsWith("😔 <b>Kechirasiz, bron bekor qilindi</b>")
                .contains("Arena &lt;Sport&gt; &amp; Co egasi bu bronni bekor qildi.")
                .contains("Toʻliq qaytariladi: <b>155 000 soʻm</b>");
    }

    @Test
    void noOpenButtonWithoutAUsableMiniAppUrl() {
        AppProperties properties = new AppProperties();
        properties.getBot().setMiniappUrl("http://not-https.test");
        BookingNotices plain = new BookingNotices(new BotTexts(), CardPricing.withDefaults(),
                new CancellationPolicy(), mock(StadiumPhotoStorage.class), properties);
        Booking noMap = booking(20);
        noMap.getStadium().setLatitude(null);

        assertThat(plain.confirmed(noMap).apply("uz").replyMarkup()).isNull();
    }

    // ---- Team games ----

    private static final UUID GAME_ID = UUID.fromString("0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5d");

    private static Game game() {
        return Game.builder().id(GAME_ID).stadium(booking(20).getStadium())
                .startsAt(booking(20).getStartsAt()).endsAt(booking(20).getEndsAt()).build();
    }

    private static GameTeam team(String name, long remainder) {
        return GameTeam.builder().team(Team.builder().name(name).build())
                .remainderPrice(remainder).build();
    }

    @Test
    void aConfirmedTeamGameNamesBothTeamsAndWhatThisTeamOwes() {
        Notice notice = notices.teamConfirmed(game(), team("Fighter", 5_000_000L), "Yunusobod <United>")
                .apply("uz");
        assertThat(notice.title()).isEqualTo("Oʻyin tasdiqlandi");
        assertThat(notice.html())
                .startsWith("⚔️ <b>Oʻyin tasdiqlandi!</b>")
                .contains("<b>Fighter</b> vs <b>Yunusobod &lt;United&gt;</b>")
                .contains("📅 Payshanba, 5-dekabr · 20:00–21:00")
                .contains("💵 Qolgan toʻlov: <b>50 000 soʻm</b>");
        assertThat(notice.replyMarkup().toString()).contains("💳 Qolganini toʻlash");
        assertThat(notice.replyMarkup().toString()).contains("startapp=game_" + GAME_ID);

        assertThat(notices.teamConfirmed(game(), team("Fighter", 0L), "X").apply("uz").html())
                .doesNotContain("Qolgan");
        assertThat(notices.teamConfirmed(game(), team("Fighter", 0L), "X").apply("ru").html())
                .startsWith("⚔️ <b>Игра подтверждена!</b>");
    }

    @Test
    void anEndedTeamGameSaysWhyAndWhetherTheMoneyComesBack() {
        assertThat(notices.teamEnded(game(), Ended.NOT_FILLED).apply("uz").html())
                .contains("Belgilangan vaqtgacha raqib jamoa topilmadi.")
                .contains("toʻliq qaytariladi");
        // A hold that never went through took nothing: no refund to promise.
        assertThat(notices.teamEnded(game(), Ended.HOLD_FAILED).apply("uz").html())
                .doesNotContain("qaytariladi");
    }

    @Test
    void aCaptainWhoLeftHearsWhetherTheirMoneyComesBack() {
        assertThat(notices.teamYouLeft(game(), true).apply("en").html())
                .startsWith("❌ <b>You left the game</b>").contains("comes back in full");
        assertThat(notices.teamYouLeft(game(), false).apply("uz").html())
                .contains("toʻlov qaytarilmaydi");
    }
}
