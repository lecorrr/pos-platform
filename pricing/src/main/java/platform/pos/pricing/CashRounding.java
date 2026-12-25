package platform.pos.pricing;

/**
 * The United States stopped making pennies in November 2025, so a store may round what is paid in cash. Cards are
 * charged to the cent.
 */
public enum CashRounding {
    NONE,
    NEAREST_NICKEL;

    private static final int NICKEL = 5;

    /** What rounding adds to an amount paid in cash: -2 to 2 cents. The amount must not be negative. */
    public long adjustmentCents(long amountCents) {
        return switch (this) {
            case NONE -> 0;
            case NEAREST_NICKEL -> (amountCents + 2) / NICKEL * NICKEL - amountCents;
        };
    }
}
