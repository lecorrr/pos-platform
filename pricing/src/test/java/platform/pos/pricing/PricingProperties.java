package platform.pos.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.LongStream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import platform.pos.pricing.Promotion.MultiBuy;
import platform.pos.pricing.Promotion.PercentOff;

/** What has to hold for any cart, not only for the ones we thought of. */
class PricingProperties {

    private static final Map<String, Integer> RATES = Map.of("general", 88_750, "grocery", 10_000, "exempt", 0);

    @Property
    void linesAddUpToTheTotals(
            @ForAll("carts") List<CartLine> cart,
            @ForAll("promotions") List<Promotion> promotions,
            @ForAll @LongRange(min = 0, max = 50_000) long rewardCents) {
        PricedCart priced = Pricing.price(new PriceBook(promotions, RATES), cart, rewardCents);

        assertThat(sum(priced.lines().stream().mapToLong(PricedCart.Line::netCents)))
                .isEqualTo(priced.netCents());
        assertThat(sum(priced.lines().stream().mapToLong(PricedCart.Line::taxCents)))
                .isEqualTo(priced.taxCents());
        assertThat(sum(priced.taxes().stream().mapToLong(PricedCart.Tax::taxableCents)))
                .isEqualTo(priced.netCents());
        assertThat(sum(priced.taxes().stream().mapToLong(PricedCart.Tax::taxCents)))
                .isEqualTo(priced.taxCents());
    }

    @Property
    void nothingIsEverNegativeAndNoLineCostsMoreThanItsShelfPrice(
            @ForAll("carts") List<CartLine> cart,
            @ForAll("promotions") List<Promotion> promotions,
            @ForAll @LongRange(min = 0, max = 50_000) long rewardCents) {
        PricedCart priced = Pricing.price(new PriceBook(promotions, RATES), cart, rewardCents);

        assertThat(priced.lines()).allSatisfy(line -> {
            assertThat(line.promotionCents()).isNotNegative();
            assertThat(line.rewardCents()).isNotNegative();
            assertThat(line.netCents()).isNotNegative();
            assertThat(line.taxCents()).isNotNegative();
            assertThat(line.netCents() + line.promotionCents() + line.rewardCents())
                    .isEqualTo(line.unitPriceCents() * line.quantity());
        });
    }

    @Property
    void theOrderOfScanningDoesNotChangeWhatIsPaid(
            @ForAll("carts") List<CartLine> cart,
            @ForAll("promotions") List<Promotion> promotions,
            @ForAll @LongRange(min = 0, max = 50_000) long rewardCents,
            @ForAll Random random) {
        List<CartLine> shuffled = new ArrayList<>(cart);
        Collections.shuffle(shuffled, random);
        PriceBook priceBook = new PriceBook(promotions, RATES);

        // With a reward, a cent may move between tax categories, so only the net total is promised.
        assertThat(Pricing.price(priceBook, shuffled, rewardCents).netCents())
                .isEqualTo(Pricing.price(priceBook, cart, rewardCents).netCents());
        assertThat(Pricing.price(priceBook, shuffled, 0).totalCents())
                .isEqualTo(Pricing.price(priceBook, cart, 0).totalCents());
    }

    @Property
    void refundsInAnyStepsGiveBackExactlyWhatWasPaid(
            @ForAll @LongRange(min = 0, max = 10_000_000) long netCents,
            @ForAll @LongRange(min = 0, max = 1_000_000) long taxCents,
            @ForAll @IntRange(min = 1, max = 60) int sold,
            @ForAll Random random) {
        long net = 0;
        long tax = 0;
        int refunded = 0;
        while (refunded < sold) {
            int quantity = 1 + random.nextInt(sold - refunded);
            RefundShare share = RefundShare.of(netCents, taxCents, sold, refunded, quantity);
            assertThat(share.netCents()).isNotNegative();
            assertThat(share.taxCents()).isNotNegative();
            net += share.netCents();
            tax += share.taxCents();
            refunded += quantity;
        }

        assertThat(net).isEqualTo(netCents);
        assertThat(tax).isEqualTo(taxCents);
    }

    @Property
    void cashIsRoundedToTheNearestNickel(@ForAll @LongRange(min = 0, max = 10_000_000) long cents) {
        long adjustment = CashRounding.NEAREST_NICKEL.adjustmentCents(cents);

        assertThat((cents + adjustment) % 5).isZero();
        assertThat(adjustment).isBetween(-2L, 2L);
        assertThat(CashRounding.NONE.adjustmentCents(cents)).isZero();
    }

    @Provide
    Arbitrary<List<CartLine>> carts() {
        Arbitrary<Long> prices = Arbitraries.longs().between(0, 50_000);
        Arbitrary<Integer> quantities = Arbitraries.integers().between(1, 24);
        Arbitrary<String> categories = Arbitraries.of("general", "grocery", "exempt");
        return Combinators.combine(prices, quantities, categories)
                .as((price, quantity, category) -> new CartLine(1, "", category, price, quantity))
                .list()
                .ofMinSize(1)
                .ofMaxSize(12)
                .map(PricingProperties::numbered);
    }

    @Provide
    Arbitrary<List<Promotion>> promotions() {
        Arbitrary<String> products = Arbitraries.integers().between(1, 12).map(number -> "p" + number);
        Arbitrary<Promotion> percentOff = Combinators.combine(
                        products, Arbitraries.integers().between(1, 1_000_000))
                .as((product, rate) -> new PercentOff("percent-" + product, product, rate));
        Arbitrary<Promotion> multiBuy = Combinators.combine(
                        products,
                        Arbitraries.integers().between(2, 6),
                        Arbitraries.longs().between(0, 100_000))
                .as((product, size, price) -> new MultiBuy("multi-" + product, product, size, price));
        return Arbitraries.oneOf(percentOff, multiBuy).list().ofMaxSize(8);
    }

    private static List<CartLine> numbered(List<CartLine> lines) {
        List<CartLine> numbered = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            CartLine line = lines.get(i);
            numbered.add(
                    new CartLine(i + 1, "p" + (i + 1), line.taxCategory(), line.unitPriceCents(), line.quantity()));
        }
        return numbered;
    }

    private static long sum(LongStream cents) {
        return cents.sum();
    }
}
