package platform.pos.pricing;

/** Arithmetic on amounts in whole cents. */
final class Cents {

    static final int MILLION = 1_000_000;

    private Cents() {}

    /** {@code cents * rateMillionths / 1_000_000}, half a cent rounded up. The amount must not be negative. */
    static long atRate(long cents, int rateMillionths) {
        return Math.addExact(Math.multiplyExact(cents, (long) rateMillionths), MILLION / 2) / MILLION;
    }

    /**
     * Splits an amount in proportion to the weights, without losing or inventing a cent: every part gets its
     * share rounded down, and the cents left over go to the parts that lost most by the rounding, the earlier
     * one first when two lost the same.
     */
    static long[] split(long amount, long[] weights) {
        long[] parts = new long[weights.length];
        long weightSum = 0;
        for (long weight : weights) {
            weightSum = Math.addExact(weightSum, weight);
        }
        if (amount == 0) {
            return parts;
        }
        if (weightSum == 0) {
            throw new IllegalArgumentException("Cannot split " + amount + " cents over parts that all weigh nothing");
        }

        long[] remainders = new long[weights.length];
        long left = amount;
        for (int i = 0; i < weights.length; i++) {
            long product = Math.multiplyExact(amount, weights[i]);
            parts[i] = product / weightSum;
            remainders[i] = product % weightSum;
            left -= parts[i];
        }
        for (; left > 0; left--) {
            int largest = 0;
            for (int i = 1; i < remainders.length; i++) {
                if (remainders[i] > remainders[largest]) {
                    largest = i;
                }
            }
            parts[largest]++;
            remainders[largest] = -1;
        }
        return parts;
    }
}
