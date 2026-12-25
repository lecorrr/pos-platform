package platform.pos.pricing;

/** One product in the cart. Prices are without tax, as they are on a shelf in the United States. */
public record CartLine(int lineNo, String productId, String taxCategory, long unitPriceCents, int quantity) {

    public static final int MAX_QUANTITY = 10_000;

    public CartLine {
        if (unitPriceCents < 0 || unitPriceCents > Pricing.MAX_CART_CENTS) {
            throw new IllegalArgumentException("Line " + lineNo + ": unit price of " + unitPriceCents + " cents");
        }
        if (quantity < 1 || quantity > MAX_QUANTITY) {
            throw new IllegalArgumentException("Line " + lineNo + ": quantity of " + quantity);
        }
    }

    long grossCents() {
        return unitPriceCents * quantity;
    }
}
