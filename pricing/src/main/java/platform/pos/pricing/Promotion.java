package platform.pos.pricing;

/**
 * A price cut on one product. A line gets the one promotion that saves the customer most; promotions do not add
 * up.
 */
public sealed interface Promotion {

    String id();

    String productId();

    /** What a line of this product saves. Never negative and never more than the line costs. */
    long savingCents(long unitPriceCents, int quantity);

    /** 15% off is 150_000 millionths. */
    record PercentOff(String id, String productId, int rateMillionths) implements Promotion {

        public PercentOff {
            if (rateMillionths <= 0 || rateMillionths > Cents.MILLION) {
                throw new IllegalArgumentException(
                        "Promotion " + id + " takes " + rateMillionths + " millionths off; it must be 1 to 1000000");
            }
        }

        @Override
        public long savingCents(long unitPriceCents, int quantity) {
            return Cents.atRate(Math.multiplyExact(unitPriceCents, (long) quantity), rateMillionths);
        }
    }

    /** "3 for $5" is a group of 3 at 500 cents. Units that do not fill a group cost their usual price. */
    record MultiBuy(String id, String productId, int groupSize, long groupPriceCents) implements Promotion {

        public MultiBuy {
            if (groupSize < 2) {
                throw new IllegalArgumentException(
                        "Promotion " + id + " has a group of " + groupSize + ", not 2 or more");
            }
            if (groupPriceCents < 0) {
                throw new IllegalArgumentException("Promotion " + id + " has a negative group price");
            }
        }

        @Override
        public long savingCents(long unitPriceCents, int quantity) {
            long savingPerGroup = Math.multiplyExact(unitPriceCents, (long) groupSize) - groupPriceCents;
            long groups = quantity / groupSize;
            return Math.max(0, Math.multiplyExact(savingPerGroup, groups));
        }
    }
}
