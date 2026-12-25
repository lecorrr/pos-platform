package platform.pos.pricing;

/**
 * What a customer gets back for some units of a line. Refunding a line in any number of steps gives back exactly
 * what was paid for it: each step is the refund of all units so far, minus the refund before it.
 */
public record RefundShare(long netCents, long taxCents) {

    public static RefundShare of(
            long lineNetCents, long lineTaxCents, int soldQuantity, int alreadyRefunded, int quantity) {
        if (quantity < 1 || alreadyRefunded < 0 || alreadyRefunded + quantity > soldQuantity) {
            throw new IllegalArgumentException("Cannot refund " + quantity + " of " + soldQuantity + " units when "
                    + alreadyRefunded + " are refunded already");
        }
        return new RefundShare(
                step(lineNetCents, soldQuantity, alreadyRefunded, quantity),
                step(lineTaxCents, soldQuantity, alreadyRefunded, quantity));
    }

    public long totalCents() {
        return netCents + taxCents;
    }

    private static long step(long cents, int soldQuantity, int alreadyRefunded, int quantity) {
        return upTo(cents, soldQuantity, alreadyRefunded + quantity) - upTo(cents, soldQuantity, alreadyRefunded);
    }

    private static long upTo(long cents, int soldQuantity, int units) {
        return Math.multiplyExact(cents, (long) units) / soldQuantity;
    }
}
