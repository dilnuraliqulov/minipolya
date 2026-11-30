package uz.minipolya.minipolya_backend.service;

import uz.minipolya.minipolya_backend.util.CardFeeSplit;

/**
 * Card charges as the services build them, with the default settings: S = 5 000 so'm, F = 25 000
 * so'm, 150 bps. Under the service-fee model a price is shown and charged as set; {@link #legacy}
 * is the old gross-up and rounding, for rows made before it.
 */
final class TestPrices {

    private static final CardPricing DEFAULTS = CardPricing.withDefaults();

    private TestPrices() {
    }

    /** The default booking service fee S, tiyin. */
    static final long SERVICE_FEE = 500_000L;

    /** A booking card charge for the player price of {@code net}: all the owner's. */
    static CardFeeSplit net(long net) {
        return DEFAULTS.toOwner(DEFAULTS.playerAmount(net));
    }

    /** A booking card charge of exactly {@code playerAmount}: all the owner's. */
    static CardFeeSplit charge(long playerAmount) {
        return DEFAULTS.toOwner(playerAmount);
    }

    /** What the player is shown for the owner's price {@code net}: the price itself. */
    static long card(long net) {
        return DEFAULTS.playerAmount(net);
    }

    /** The old conversion (gross-up, 5 000 so'm step), for reading rows from before the model. */
    static long legacy(long net) {
        return DEFAULTS.legacyPlayerAmount(net);
    }
}
