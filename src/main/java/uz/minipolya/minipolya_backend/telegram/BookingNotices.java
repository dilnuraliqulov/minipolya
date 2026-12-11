package uz.minipolya.minipolya_backend.telegram;

import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.StadiumPhoto;
import uz.minipolya.minipolya_backend.service.BookingResponseFactory;
import uz.minipolya.minipolya_backend.service.CardPricing;
import uz.minipolya.minipolya_backend.service.StadiumPhotoStorage;
import uz.minipolya.minipolya_backend.util.CancellationPolicy;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The bot's messages about a booking or a team game, in the user's language (texts in {@code bot_*.properties},
 * keys {@code notice.*}): what was booked, when, the money, and buttons that open the right page
 * of the Mini App ({@code startapp=booking_<id>}, {@code game_<id>} …) or the map.
 *
 * <p>Every figure is read from the booking now, in the caller's transaction, and the result is
 * a function of the language only — {@code NotificationService} picks the user's language and
 * saves and sends it in its own transaction, where the booking's lazy parts are out of reach.
 * Nothing here computes money: the amounts are the ones every booking view shows.
 */
@Component
public class BookingNotices {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final BotTexts texts;
    private final CardPricing cardPricing;
    private final CancellationPolicy cancellationPolicy;
    private final StadiumPhotoStorage photoStorage;
    private final AppProperties appProperties;

    public BookingNotices(BotTexts texts, CardPricing cardPricing, CancellationPolicy cancellationPolicy,
                          StadiumPhotoStorage photoStorage, AppProperties appProperties) {
        this.texts = texts;
        this.cardPricing = cardPricing;
        this.cancellationPolicy = cancellationPolicy;
        this.photoStorage = photoStorage;
        this.appProperties = appProperties;
    }

    /** A message ready to save and send: its title, its HTML body, buttons, and a photo when it has one. */
    public record Notice(String title, String html, Object replyMarkup, Path photo) {

        /** The body without HTML tags, for the in-app list. */
        public String plainText() {
            return html.replaceAll("<[^>]+>", "")
                    .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        }
    }

    /**
     * "Broningiz muvaffaqiyatli tasdiqlandi!": the stadium's photo, the stadium and its district,
     * the day and the hours on their own lines, then the payment (paid, left, total) and the
     * free-cancellation deadline.
     */
    public Function<String, Notice> confirmed(Booking booking) {
        Facts f = facts(booking);
        long total = cardPricing.playerPrice(booking);
        long remaining = BookingResponseFactory.remainingAmount(booking, cardPricing);
        long paid = Math.max(0, total - remaining);
        OffsetDateTime deadline = cancellationPolicy.deadline(booking);
        boolean deadlineAhead = deadline.isAfter(OffsetDateTime.now(ZoneOffset.UTC));
        Path photo = firstPhoto(booking.getStadium());
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.confirmed.title")).append("\n\n");
            appendPlaceLines(body, lang, f);
            if (total > 0) {
                body.append('\n').append(texts.get(lang, "notice.confirmed.payment")).append('\n');
                if (paid > 0) {
                    body.append(texts.get(lang, "notice.confirmed.paid", "amount", money(lang, paid))).append('\n');
                }
                if (remaining > 0) {
                    body.append(texts.get(lang, "notice.confirmed.remaining", "amount", money(lang, remaining)))
                            .append('\n');
                }
                body.append(texts.get(lang, "notice.confirmed.total", "amount", money(lang, total))).append('\n');
                if (remaining > 0) {
                    body.append('\n').append(texts.get(lang, "notice.confirmed.rest_hint")).append('\n');
                }
            }
            if (deadlineAhead) {
                body.append('\n').append(texts.get(lang, "notice.free_cancel_until",
                        "when", dateTime(lang, deadline)));
            }
            return new Notice(texts.get(lang, "notice.confirmed.name"), body.toString().trim(),
                    buttons(payRow(lang, remaining, "booking_" + f.id),
                            row(openButton(lang, "notice.button.booking", "booking_" + f.id), mapButton(lang, f))),
                    photo);
        };
    }

    /**
     * The reminder before the game. The booker also sees what is left to pay; a player of a
     * game on that booking does not — that money is not theirs.
     */
    public Function<String, Notice> reminder(Booking booking, boolean booker) {
        Facts f = facts(booking);
        long remaining = booker ? BookingResponseFactory.remainingAmount(booking, cardPricing) : 0L;
        String page = booking.getGameId() != null && !booker
                ? "game_" + booking.getGameId()
                : "booking_" + f.id;
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.reminder.title", "time", f.startTime)).append("\n\n");
            appendPlace(body, lang, f);
            if (remaining > 0) {
                body.append('\n').append(texts.get(lang, "notice.remaining_on_site",
                        "amount", money(lang, remaining)));
            }
            return new Notice(texts.get(lang, "notice.reminder.name"), body.toString().trim(),
                    buttons(payRow(lang, remaining, "booking_" + f.id),
                            row(mapButton(lang, f), openButton(lang, "notice.button.booking_short", page))),
                    null);
        };
    }

    /**
     * The player cancelled. {@code inTime}: inside the free-cancellation window (the policy's
     * answer, never inferred from the amount); {@code refund} is what was actually given back;
     * {@code paidBefore} is what they had paid. Only a late cancellation is told the money is
     * kept — in time with nothing given back yet (the refund still being settled, or refused
     * by the provider and sent for review) says the refund is due but not confirmed.
     */
    public Function<String, Notice> cancelledByUser(Booking booking, boolean inTime, long refund,
                                                    long paidBefore) {
        Facts f = facts(booking);
        String hours = Integer.toString(booking.getStadium().getCancellationHours());
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.cancelled.title")).append("\n\n");
            appendPlaceLines(body, lang, f);
            if (refund > 0 || paidBefore > 0) {
                body.append('\n').append(texts.get(lang, "notice.cancelled.payment")).append("\n\n");
            }
            if (refund > 0) {
                body.append(texts.get(lang, "notice.cancelled.refund", "amount", money(lang, refund)));
            } else if (paidBefore > 0 && inTime) {
                body.append(texts.get(lang, "notice.cancelled.refund_pending"));
            } else if (paidBefore > 0) {
                body.append(texts.get(lang, "notice.cancelled.no_refund",
                                "hours", hours, "amount", money(lang, paidBefore)))
                        .append("\n\n").append(texts.get(lang, "notice.cancelled.rule"));
            }
            return new Notice(texts.get(lang, "notice.cancelled.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.other_time", "stadium_" + f.stadiumId))), null);
        };
    }

    /** The owner cancelled: never the player's fault, so it says sorry and that everything comes back. */
    public Function<String, Notice> cancelledByOwner(Booking booking, long refund) {
        Facts f = facts(booking);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.owner_cancelled.title")).append("\n")
                    .append(texts.get(lang, "notice.owner_cancelled.text", "stadium", f.stadiumHtml))
                    .append("\n\n");
            appendPlace(body, lang, f);
            if (refund > 0) {
                body.append('\n').append(texts.get(lang, "notice.refund_full", "amount", money(lang, refund)));
            }
            return new Notice(texts.get(lang, "notice.owner_cancelled.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.other_pitch", null))), null);
        };
    }

    /** The hold lapsed and someone else took the hour before the payment arrived: the money goes back. */
    public Function<String, Notice> slotTaken(Booking booking, long refund) {
        Facts f = facts(booking);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.slot_taken.title")).append("\n")
                    .append(texts.get(lang, "notice.slot_taken.text")).append("\n\n");
            appendPlace(body, lang, f);
            if (refund > 0) {
                body.append('\n').append(texts.get(lang, "notice.refund", "amount", money(lang, refund)));
            }
            return new Notice(texts.get(lang, "notice.slot_taken.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.other_time", "stadium_" + f.stadiumId))), null);
        };
    }

    /** The booking was never paid and its hold ran out. */
    public Function<String, Notice> expired(Booking booking) {
        Facts f = facts(booking);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.expired.title")).append("\n")
                    .append(texts.get(lang, "notice.expired.text")).append("\n\n");
            appendPlace(body, lang, f);
            return new Notice(texts.get(lang, "notice.expired.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.book_again", "stadium_" + f.stadiumId))), null);
        };
    }

    /** A recurring booking: this week's booking was made and waits for payment, or its hour was taken. */
    public Function<String, Notice> series(String stadiumName, LocalDate date, boolean created, UUID stadiumId) {
        String stadium = TelegramHtml.escape(stadiumName);
        return lang -> {
            String key = created ? "notice.series.created" : "notice.series.taken";
            String body = texts.get(lang, key + ".title") + "\n\n"
                    + texts.get(lang, key + ".text", "stadium", stadium, "date", date(lang, date));
            Object markup = created
                    ? buttons(row(openButton(lang, "notice.button.pay", null)))
                    : buttons(row(openButton(lang, "notice.button.other_time", "stadium_" + stadiumId)));
            return new Notice(texts.get(lang, key + ".name"), body, markup, null);
        };
    }

    // ---- Team games ----

    /** Why a team game ended without being played; each says so in its own words. */
    public enum Ended {
        NOT_FILLED("not_filled", true),
        OPPONENT_LATE("opponent_late", true),
        HOLD_FAILED("hold_failed", false),
        CAPTURE_FAILED("capture_failed", true),
        SLOT_TAKEN("slot_taken", true),
        PITCH_UNAVAILABLE("pitch_unavailable", true);

        private final String key;
        /** The team's money comes back (a hold that never went through took none). */
        private final boolean refunded;

        Ended(String key, boolean refunded) {
            this.key = key;
            this.refunded = refunded;
        }
    }

    /**
     * "Oʻyin tasdiqlandi!" to one team's captain: both teams, the pitch's photo, when, and what
     * that team still owes (the amount the game page shows: {@code teamRemainderPrice} while
     * it owes the rest).
     */
    public Function<String, Notice> teamConfirmed(Game game, GameTeam mine, String opponentName) {
        Facts f = facts(game);
        String home = TelegramHtml.escape(mine.getTeam() == null ? "" : mine.getTeam().getName());
        String away = TelegramHtml.escape(opponentName == null ? "" : opponentName);
        long remaining = mine.owesRemainder() ? cardPricing.teamRemainderPrice(mine) : 0L;
        Path photo = firstPhoto(game.getStadium());
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.team.confirmed.title")).append('\n')
                    .append(texts.get(lang, "notice.team.versus", "home", home, "away", away)).append("\n\n");
            appendPlace(body, lang, f);
            if (remaining > 0) {
                body.append('\n').append(texts.get(lang, "notice.remaining", "amount", money(lang, remaining)));
            }
            return new Notice(texts.get(lang, "notice.team.confirmed.name"), body.toString().trim(),
                    buttons(payRow(lang, remaining, "game_" + f.id),
                            row(openButton(lang, "notice.button.game", "game_" + f.id), mapButton(lang, f))),
                    photo);
        };
    }

    /** The other team walked out in time: the game is open again and looks for a new one. */
    public Function<String, Notice> teamOpponentLeft(Game game) {
        Facts f = facts(game);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.team.opponent_left.title")).append('\n')
                    .append(texts.get(lang, "notice.team.opponent_left.text")).append("\n\n");
            appendPlace(body, lang, f);
            return new Notice(texts.get(lang, "notice.team.opponent_left.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.game", "game_" + f.id))), null);
        };
    }

    /** The captain took their own team out; {@code refunded} says whether its money comes back. */
    public Function<String, Notice> teamYouLeft(Game game, boolean refunded) {
        Facts f = facts(game);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.team.you_left.title")).append("\n\n");
            appendPlace(body, lang, f);
            body.append('\n').append(texts.get(lang, refunded ? "notice.team.refund" : "notice.no_refund"));
            return new Notice(texts.get(lang, "notice.team.you_left.name"), body.toString().trim(),
                    buttons(row(openButton(lang, "notice.button.other_time", "stadium_" + f.stadiumId))), null);
        };
    }

    /** The game is over before it was played, for {@code why}; the team's money comes back. */
    public Function<String, Notice> teamEnded(Game game, Ended why) {
        Facts f = facts(game);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.team.ended.title")).append('\n')
                    .append(texts.get(lang, "notice.team.ended." + why.key)).append("\n\n");
            appendPlace(body, lang, f);
            if (why.refunded) {
                body.append('\n').append(texts.get(lang, "notice.team.refund"));
            }
            String button = why == Ended.PITCH_UNAVAILABLE ? "notice.button.other_pitch" : "notice.button.other_time";
            String page = why == Ended.PITCH_UNAVAILABLE ? null : "stadium_" + f.stadiumId;
            return new Notice(texts.get(lang, "notice.team.ended.name"), body.toString().trim(),
                    buttons(row(openButton(lang, button, page))), null);
        };
    }

    /** To the owner: a team left a confirmed game, so the booking it held is cancelled. */
    public Function<String, Notice> teamSlotFreed(Game game) {
        Facts f = facts(game);
        return lang -> {
            StringBuilder body = new StringBuilder();
            body.append(texts.get(lang, "notice.team.slot_freed.title")).append('\n')
                    .append(texts.get(lang, "notice.team.slot_freed.text")).append("\n\n");
            appendPlace(body, lang, f);
            return new Notice(texts.get(lang, "notice.team.slot_freed.name"), body.toString().trim(), null, null);
        };
    }

    // ---- The parts ----

    /** What every message repeats: the stadium (and district), then the day and the hours. */
    private void appendPlace(StringBuilder body, String lang, Facts f) {
        body.append("🏟 <b>").append(f.stadiumHtml).append("</b>");
        if (f.districtHtml != null) {
            body.append(" · ").append(f.districtHtml);
        }
        body.append('\n')
                .append("📅 ").append(date(lang, f.startsAt.toLocalDate()))
                .append(" · ").append(f.startTime).append('–').append(f.endTime)
                .append('\n');
    }

    /**
     * The longer layout of the confirmation and the cancellation: the stadium, its district on
     * its own line, then the date and the hours on lines of their own, and a blank line.
     */
    private void appendPlaceLines(StringBuilder body, String lang, Facts f) {
        body.append("🏟 <b>").append(f.stadiumHtml).append("</b>\n");
        if (f.districtHtml != null) {
            body.append(texts.get(lang, "notice.confirmed.district", "district", f.districtHtml)).append('\n');
        }
        body.append('\n')
                .append(dateParts(lang, "notice.confirmed.date", f.startsAt.toLocalDate())).append('\n')
                .append(texts.get(lang, "notice.confirmed.time", "time", f.startTime + "–" + f.endTime))
                .append('\n');
    }

    private record Facts(UUID id, UUID stadiumId, String stadiumHtml, String districtHtml,
                         ZonedDateTime startsAt, String startTime, String endTime,
                         Double latitude, Double longitude) {
    }

    private static Facts facts(Booking booking) {
        return facts(booking.getId(), booking.getStadium(), booking.getStartsAt(), booking.getEndsAt());
    }

    private static Facts facts(Game game) {
        return facts(game.getId(), game.getStadium(), game.getStartsAt(), game.getEndsAt());
    }

    private static Facts facts(UUID id, Stadium stadium, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        ZonedDateTime start = startsAt.atZoneSameInstant(TASHKENT);
        ZonedDateTime end = endsAt != null ? endsAt.atZoneSameInstant(TASHKENT) : start.plusHours(1);
        String district = stadium.getDistrict() == null || stadium.getDistrict().isBlank()
                ? null : TelegramHtml.escape(stadium.getDistrict());
        return new Facts(id, stadium.getId(), TelegramHtml.escape(stadium.getName()), district,
                start, start.format(TIME), end.format(TIME),
                stadium.getLatitude() == null ? null : stadium.getLatitude().doubleValue(),
                stadium.getLongitude() == null ? null : stadium.getLongitude().doubleValue());
    }

    /** The stadium's first photo as a file on disk, or null (no photo, or not stored here). */
    private Path firstPhoto(Stadium stadium) {
        try {
            return stadium.getPhotos().stream()
                    .min(Comparator.comparingInt(StadiumPhoto::getPosition))
                    .map(StadiumPhoto::getUrl)
                    .filter(url -> url != null && url.startsWith(StadiumPhotoStorage.URL_PREFIX))
                    .flatMap(url -> photoStorage.find(stadium.getId(),
                            url.substring(url.lastIndexOf('/') + 1)))
                    .map(StadiumPhotoStorage.StoredFile::path)
                    .orElse(null);
        } catch (RuntimeException ex) {
            return null; // the photo is a nicety: never lose the message over it
        }
    }

    /** "155 000 soʻm" — tiyin to whole soʻm, grouped by thousands. */
    String money(String lang, long tiyin) {
        String digits = Long.toString(Math.round(tiyin / 100.0));
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                grouped.append(' ');
            }
            grouped.append(digits.charAt(i));
        }
        return texts.get(lang, "notice.money", "amount", grouped.toString());
    }

    /** "Payshanba, 4-dekabr" in the user's language (names from the bundle; Monday first). */
    String date(String lang, LocalDate date) {
        return dateParts(lang, "notice.date", date);
    }

    /**
     * {@code key}'s pattern filled with the names of {@code date}: {weekday}, {weekday_lower}
     * (for a weekday that follows the date), {day} and {month}.
     */
    private String dateParts(String lang, String key, LocalDate date) {
        String[] weekdays = texts.get(lang, "notice.weekdays").split(",");
        String[] months = texts.get(lang, "notice.months").split(",");
        String weekday = weekdays[date.getDayOfWeek().getValue() - 1].trim();
        return texts.get(lang, key,
                "weekday", weekday,
                "weekday_lower", weekday.toLowerCase(java.util.Locale.ROOT),
                "day", Integer.toString(date.getDayOfMonth()),
                "month", months[date.getMonthValue() - 1].trim());
    }

    private String dateTime(String lang, OffsetDateTime instant) {
        ZonedDateTime local = instant.atZoneSameInstant(TASHKENT);
        return texts.get(lang, "notice.date_time", "date", date(lang, local.toLocalDate()),
                "time", local.format(TIME));
    }

    /** A button opening the Mini App on {@code startParam}'s page; none when MINIAPP_URL is unusable. */
    private Map<String, Object> openButton(String lang, String textKey, String startParam) {
        String base = appProperties.getBot().getMiniappUrl();
        if (!MiniAppUrl.usable(base)) {
            return null;
        }
        base = base.trim();
        String url = startParam == null ? base
                : base + (base.contains("?") ? "&" : "?") + "startapp=" + startParam;
        return TelegramKeyboards.webAppButton(texts.get(lang, textKey), url);
    }

    /** "Yoʻl": the pitch in Yandex Maps, the same link the Mini App's location card opens. */
    private Map<String, Object> mapButton(String lang, Facts f) {
        if (f.latitude == null || f.longitude == null) {
            return null;
        }
        return TelegramKeyboards.urlButton(texts.get(lang, "notice.button.map"),
                "https://yandex.uz/maps/?pt=" + f.longitude + "," + f.latitude + "&z=17&l=map");
    }

    @SafeVarargs
    private static List<Map<String, Object>> row(Map<String, Object>... buttons) {
        List<Map<String, Object>> row = new ArrayList<>();
        for (Map<String, Object> button : buttons) {
            if (button != null) {
                row.add(button);
            }
        }
        return row;
    }

    /** "Qolganini toʻlash" on a row of its own, opening the page that takes the rest; none when nothing is owed. */
    private List<Map<String, Object>> payRow(String lang, long remaining, String page) {
        return remaining > 0 ? row(openButton(lang, "notice.button.pay_rest", page)) : List.of();
    }

    /** The keyboard, one row per argument; empty rows are left out, and no rows at all is no keyboard. */
    @SafeVarargs
    private static Object buttons(List<Map<String, Object>>... rows) {
        List<List<Map<String, Object>>> kept = new ArrayList<>();
        for (List<Map<String, Object>> row : rows) {
            if (!row.isEmpty()) {
                kept.add(row);
            }
        }
        return kept.isEmpty() ? null : TelegramKeyboards.inlineRows(kept);
    }
}
