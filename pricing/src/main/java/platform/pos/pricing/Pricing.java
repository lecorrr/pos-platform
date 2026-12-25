package platform.pos.pricing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Prices a cart: promotions first, then the loyalty reward, then tax on what is left. */
public final class Pricing {

    /** A million dollars. Above it somebody mistyped, and below it no product of two amounts leaves a {@code long}. */
    public static final long MAX_CART_CENTS = 100_000_000;

    private Pricing() {}

    /**
     * Prices the cart by the rules of one price book.
     *
     * @param rewardCents a loyalty reward for the whole cart. The store itself gives it, so it lowers the taxable
     *     price, unlike a manufacturer's coupon. What exceeds the cart is not given out.
     */
    public static PricedCart price(PriceBook priceBook, List<CartLine> cart, long rewardCents) {
        requireValid(cart);
        if (rewardCents < 0) {
            throw new IllegalArgumentException("A reward of " + rewardCents + " cents");
        }

        int size = cart.size();
        List<Optional<Promotion>> promotions = new ArrayList<>(size);
        long[] promotionCents = new long[size];
        long[] beforeReward = new long[size];
        long beforeRewardSum = 0;
        for (int i = 0; i < size; i++) {
            CartLine line = cart.get(i);
            Optional<Promotion> best = priceBook.bestPromotion(line);
            promotions.add(best);
            promotionCents[i] =
                    best.map(promotion -> PriceBook.saving(promotion, line)).orElse(0L);
            beforeReward[i] = line.grossCents() - promotionCents[i];
            beforeRewardSum += beforeReward[i];
        }

        long[] reward = Cents.split(Math.min(rewardCents, beforeRewardSum), beforeReward);
        long[] net = new long[size];
        long netSum = 0;
        for (int i = 0; i < size; i++) {
            net[i] = beforeReward[i] - reward[i];
            netSum += net[i];
        }

        long[] tax = new long[size];
        List<PricedCart.Tax> taxes = taxByCategory(priceBook, cart, net, tax);

        List<PricedCart.Line> lines = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            CartLine line = cart.get(i);
            lines.add(new PricedCart.Line(
                    line.lineNo(),
                    line.productId(),
                    line.quantity(),
                    line.unitPriceCents(),
                    promotions.get(i).map(Promotion::id).orElse(null),
                    promotionCents[i],
                    reward[i],
                    net[i],
                    tax[i]));
        }
        long taxSum = taxes.stream().mapToLong(PricedCart.Tax::taxCents).sum();
        return new PricedCart(lines, taxes, netSum, taxSum);
    }

    /** Computes the tax of each category and writes every line's share of it into {@code lineTax}. */
    private static List<PricedCart.Tax> taxByCategory(
            PriceBook priceBook, List<CartLine> cart, long[] net, long[] lineTax) {
        TreeMap<String, List<Integer>> indexesByCategory = new TreeMap<>();
        for (int i = 0; i < cart.size(); i++) {
            indexesByCategory
                    .computeIfAbsent(cart.get(i).taxCategory(), category -> new ArrayList<>())
                    .add(i);
        }

        List<PricedCart.Tax> taxes = new ArrayList<>(indexesByCategory.size());
        indexesByCategory.forEach((category, indexes) -> {
            long[] taxable = indexes.stream().mapToLong(i -> net[i]).toArray();
            long taxableSum = 0;
            for (long cents : taxable) {
                taxableSum += cents;
            }
            int rate = priceBook.taxRate(category);
            long taxCents = Cents.atRate(taxableSum, rate);
            long[] shares = Cents.split(taxCents, taxable);
            for (int i = 0; i < shares.length; i++) {
                lineTax[indexes.get(i)] = shares[i];
            }
            taxes.add(new PricedCart.Tax(category, rate, taxableSum, taxCents));
        });
        return taxes;
    }

    private static void requireValid(List<CartLine> cart) {
        if (cart.isEmpty()) {
            throw new IllegalArgumentException("The cart is empty");
        }
        long grossCents = 0;
        Set<Integer> lineNos = new HashSet<>();
        Set<String> products = new HashSet<>();
        for (CartLine line : cart) {
            grossCents += line.grossCents();
            if (!lineNos.add(line.lineNo())) {
                throw new IllegalArgumentException("Two lines have number " + line.lineNo());
            }
            // Two lines of one product would each miss the group of a "3 for $5".
            if (!products.add(line.productId())) {
                throw new IllegalArgumentException("Product " + line.productId() + " is on two lines");
            }
        }
        if (grossCents > MAX_CART_CENTS) {
            throw new IllegalArgumentException(
                    "The cart costs " + grossCents + " cents, over the limit of " + MAX_CART_CENTS);
        }
    }
}
