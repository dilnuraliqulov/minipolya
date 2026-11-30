package uz.minipolya.minipolya_backend.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.PlatformSettings;
import uz.minipolya.minipolya_backend.util.BookingPaymentQuote;
import uz.minipolya.minipolya_backend.util.CardFeeSplit;
import uz.minipolya.minipolya_backend.util.PriceCalculator;
import uz.minipolya.minipolya_backend.util.TeamPaymentQuote;

import java.util.function.Supplier;

/**
 * Prices and splits with the platform settings in force now — the one place that reads the
 * fees and {@code card_fee_bps}.
 *
 * <p><b>The service-fee model (changeset 057).</b> The owner's price is shown exactly as set:
 * no gross-up and no rounding anywhere. The platform's money is a separate fee on top — S per
 * ordinary booking ({@code booking_service_fee}), F per team on a team game
 * ({@code team_game_platform_fee}) — paid as its own split; ATMOS takes its rate from each
 * split. A stadium's minimum M includes the fee. See {@link BookingPaymentQuote} and
 * {@link TeamPaymentQuote}.
 *
 * <p>Fees are frozen per row: a booking stores its S ({@code bookings.service_fee}), a team its
 * F ({@code game_teams.fee_amount}, {@code service_fee}) and its amounts, a payment its splits.
 * A settings change never touches an existing booking, game, hold or remainder.
 *
 * <p>Rows from before the model keep their stored amounts; where one has none (a {@code net}
 * booking without a card price, a team from before changeset 052) the old conversion is read
 * with {@link #legacyPlayerAmount}, at the rounding step that was in force
 * ({@link #LEGACY_ROUNDING_STEP}).
 */
@Component
public class CardPricing {

    /** The rounding step in force before the service-fee model (changeset 049), for old rows only. */
    public static final long LEGACY_ROUNDING_STEP = 500_000L;

    private final Supplier<PlatformSettings> settings;

    @Autowired
    public CardPricing(PlatformSettingsService platformSettingsService) {
        this(platformSettingsService::current);
    }

    /** Fixed settings — for tests and for previews of a settings change. */
    public CardPricing(Supplier<PlatformSettings> settings) {
        this.settings = settings;
    }

    /** With the default settings: S 5 000, F 25 000, 150 bps, default minimum 50 000 so'm. */
    public static CardPricing withDefaults() {
        PlatformSettings defaults = PlatformSettings.builder().build();
        return new CardPricing(() -> defaults);
    }

    /**
     * These settings read once and kept: for building a list, where reading the settings
     * row for every item would cost a query per row.
     */
    public CardPricing snapshot() {
        PlatformSettings fixed = settings.get();
        return new CardPricing(() -> fixed);
    }

    public int cardFeeBps() {
        return settings.get().getCardFeeBps();
    }

    /** The per-team platform fee on a team game (F), tiyin. */
    public long teamGameFee() {
        return settings.get().getTeamGamePlatformFee();
    }

    /** The platform's service fee on an ordinary booking (S), tiyin. */
    public long bookingServiceFee() {
        return settings.get().getBookingServiceFee();
    }

    /**
     * The minimum in force for a stadium (tiyin): its own {@code min_booking_amount}, or the
     * platform's {@code default_min_booking_amount} when it has none. It includes the fee; a
     * minimum not above the fee is kept as it is, and the quotes then offer only the full
     * payment, saying why.
     */
    public long effectiveMinimum(Long stadiumMinimum) {
        return stadiumMinimum != null && stadiumMinimum > 0
                ? stadiumMinimum
                : settings.get().getDefaultMinBookingAmount();
    }

    /**
     * The price players are shown for this owner's price: the owner's price itself, exactly as
     * set (rule A). What a booking costs altogether is {@link #bookingQuote}.
     */
    public long playerAmount(long ownerPrice) {
        return ownerPrice;
    }

    /** The old conversion (gross-up, rounding), only for reading rows made before the model. */
    public long legacyPlayerAmount(long ownerPrice) {
        return PriceCalculator.legacyPlayerAmount(ownerPrice, cardFeeBps(), LEGACY_ROUNDING_STEP);
    }

    /** An ordinary booking of an hour priced {@code pitchPrice} at a stadium with this minimum. */
    public BookingPaymentQuote bookingQuote(long pitchPrice, Long stadiumMinimum) {
        return BookingPaymentQuote.of(pitchPrice, effectiveMinimum(stadiumMinimum), bookingServiceFee());
    }

    /** A card payment that is all the owner's: a remainder, or a booking from before the model. */
    public CardFeeSplit toOwner(long playerAmount) {
        return CardFeeSplit.toOwner(playerAmount, cardFeeBps());
    }

    /**
     * A booking's first card payment (full or minimum, or its retry): the booking's frozen S to
     * the platform, the rest to the owner. A booking without S (made before the model, or a
     * series booking of an older series) is all the owner's.
     */
    public CardFeeSplit bookingFirstSplit(Booking booking, long amount) {
        long fee = booking.getServiceFee() == null ? 0L : booking.getServiceFee();
        return CardFeeSplit.withPlatformFee(amount, fee, cardFeeBps());
    }

    /**
     * What a team's card is charged (or held) on joining: its stored join price, the platform's
     * split exactly its frozen fee F, the rest the owner's.
     */
    public CardFeeSplit joinSplit(GameTeam team) {
        return CardFeeSplit.withPlatformFee(teamJoinPrice(team), team.getFeeAmount(), cardFeeBps());
    }

    /**
     * What one side of a team game may pay — minimum or full — with the settings in force now,
     * from the game's pitch price and the stadium's own minimum (null = default).
     */
    public TeamPaymentQuote teamQuote(long price, Long stadiumMinimum, GameParticipant.Side side) {
        return TeamPaymentQuote.of(price, effectiveMinimum(stadiumMinimum), teamGameFee(), side);
    }

    /**
     * What this team pays on joining: the stored {@code join_price}; on a row from before
     * changeset 052, the old {@code legacyPlayerAmount(advance + fee)}.
     */
    public long teamJoinPrice(GameTeam team) {
        return team.getJoinPrice() != null
                ? team.getJoinPrice()
                : teamJoinPrice(team.getAdvanceAmount(), team.getFeeAmount());
    }

    /**
     * This team's remainder — the same in the app and in cash: the stored
     * {@code remainder_price}; on an older row the old {@code legacyPlayerAmount(remainder)}.
     */
    public long teamRemainderPrice(GameTeam team) {
        return team.getRemainderPrice() != null
                ? team.getRemainderPrice()
                : teamRemainderPrice(team.getRemainderAmount());
    }

    /** What a team pays on joining, from its advance and the fee (rows before changeset 052). */
    public long teamJoinPrice(long advance, long fee) {
        return legacyPlayerAmount(advance + fee);
    }

    /** A team's remainder as players see it (rows before changeset 052). */
    public long teamRemainderPrice(long remainder) {
        return remainder > 0 ? legacyPlayerAmount(remainder) : 0L;
    }

    /** A team's remainder paid in the app: all the owner's. */
    public CardFeeSplit teamRemainderSplit(GameTeam team) {
        return toOwner(teamRemainderPrice(team));
    }

    /**
     * One player's share of a friends game: pitch share plus the service fee, no gross-up; the
     * service fee is the platform's split, the rest the owner's.
     */
    public CardFeeSplit gameShareSplit(Game game) {
        long fee = game.getServiceFeePerPerson() == null ? 0 : game.getServiceFeePerPerson();
        return CardFeeSplit.withPlatformFee(gameShareNet(game) + fee, fee, cardFeeBps());
    }

    /** One player's share of the pitch, in the owner's terms. */
    public static long gameShareNet(Game game) {
        int players = game.getMaxPlayers() == null || game.getMaxPlayers() < 1 ? 1 : game.getMaxPlayers();
        return game.getTotalPrice() / players;
    }

    /**
     * What is left for the player to pay on a booking. Under {@code player_price} (every booking
     * since changeset 040, the service-fee ones included) it is simply {@code card_price − paid};
     * an older {@code net} booking kept the owner's terms, and its rest is converted the old way.
     */
    public long remainingForPlayer(Booking booking) {
        long remaining = booking.getRemainingAmount();
        if (remaining == 0 || booking.getPricingModel() == Booking.PricingModel.PLAYER_PRICE) {
            return remaining;
        }
        return legacyPlayerAmount(remaining);
    }

    /** The whole booking as players pay it: its stored card price, or converted on an older one. */
    public long playerPrice(Booking booking) {
        if (booking.getCardPrice() != null) {
            return booking.getCardPrice();
        }
        if (booking.getPrice() == null) {
            return 0L;
        }
        return booking.isWalkin() ? booking.getPrice() : legacyPlayerAmount(booking.getPrice());
    }

    /** What the owner keeps of a card split once ATMOS has taken its fee. */
    public long ownerReceives(long ownerAmount) {
        return PriceCalculator.netAfterFee(ownerAmount, cardFeeBps());
    }

    /** What ATMOS takes of one card payment: its rate on each split. */
    public long atmosFee(Payment payment) {
        long owner = payment.getOwnerAmount() == null ? 0L : payment.getOwnerAmount();
        long platform = payment.getPlatformAmount() == null ? 0L : payment.getPlatformAmount();
        int bps = cardFeeBps();
        return PriceCalculator.feeOf(owner, bps) + PriceCalculator.feeOf(platform, bps);
    }

    /**
     * The largest owner price shown at most {@code playerPrice} — to filter by what players
     * see. Prices are shown as set, so it is the figure itself.
     */
    public long maxNetFor(long playerPrice) {
        return playerPrice;
    }
}
