package platform.pos.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import platform.pos.pricing.Promotion.MultiBuy;
import platform.pos.pricing.Promotion.PercentOff;

class PricingTest {

    private static final Map<String, Integer> NEW_YORK = Map.of("general", 88_750, "clothing-under-110", 0);

    @Test
    void addsTaxOnTheWholeSaleAndNotLineByLine() {
        PricedCart cart =
                price(List.of(), List.of(line(1, "pen", 149, 1), line(2, "cap", 149, 1), line(3, "mug", 149, 1)), 0);

        // 447 * 8.875% = 39.67. Line by line it would be 3 * 13 = 39.
        assertThat(cart.taxCents()).isEqualTo(40);
        assertThat(cart.netCents()).isEqualTo(447);
        assertThat(cart.totalCents()).isEqualTo(487);
        assertThat(cart.lines()).extracting(PricedCart.Line::taxCents).containsExactly(14L, 13L, 13L);
    }

    @Test
    void taxesEachCategoryAtItsOwnRate() {
        List<CartLine> lines = List.of(
                line(1, "mug", 1_000, 1),
                new CartLine(2, "shirt", "clothing-under-110", 2_500, 2),
                line(3, "pen", 200, 1));

        PricedCart cart = price(List.of(), lines, 0);

        assertThat(cart.taxes())
                .containsExactly(
                        new PricedCart.Tax("clothing-under-110", 0, 5_000, 0),
                        new PricedCart.Tax("general", 88_750, 1_200, 107));
        assertThat(cart.lines()).extracting(PricedCart.Line::taxCents).containsExactly(89L, 0L, 18L);
    }

    @ParameterizedTest(name = "{0} cents")
    @CsvSource({"40, 4", "50, 4", "51, 5", "56, 5"})
    void roundsHalfACentOfTaxUp(long unitPriceCents, long taxCents) {
        // At 9%: 3.6, 4.5 rounds to 5, 4.59, 5.04. At 8.875%: 3.55, 4.4375, 4.526, 4.97.
        assertThat(price(List.of(), List.of(line(1, "pen", unitPriceCents, 1)), 0)
                        .taxCents())
                .isEqualTo(taxCents);
        assertThat(Pricing.price(new PriceBook(List.of(), Map.of("general", 90_000)), List.of(line(1, "pen", 50, 1)), 0)
                        .taxCents())
                .isEqualTo(5);
    }

    @Test
    void aLineGetsThePromotionThatSavesMostAndOnlyThatOne() {
        List<Promotion> promotions = List.of(
                new PercentOff("ten", "soda", 100_000),
                new MultiBuy("three-for-five", "soda", 3, 500),
                new PercentOff("other-product", "chips", 900_000));

        PricedCart three = price(promotions, List.of(line(1, "soda", 199, 3)), 0);
        PricedCart two = price(promotions, List.of(line(1, "soda", 199, 2)), 0);

        assertThat(three.lines().getFirst().promotionId()).isEqualTo("three-for-five");
        assertThat(three.lines().getFirst().promotionCents()).isEqualTo(97);
        assertThat(three.netCents()).isEqualTo(500);
        assertThat(two.lines().getFirst().promotionId()).isEqualTo("ten");
        assertThat(two.netCents()).isEqualTo(398 - 40);
    }

    @Test
    void betweenEqualPromotionsTheSmallerIdWins() {
        List<Promotion> promotions = List.of(
                new PercentOff("b", "soda", 100_000),
                new PercentOff("a", "soda", 100_000),
                new PercentOff("c", "soda", 100_000));

        assertThat(price(promotions, List.of(line(1, "soda", 200, 1)), 0)
                        .lines()
                        .getFirst()
                        .promotionId())
                .isEqualTo("a");
    }

    @Test
    void aPromotionThatSavesNothingIsNotNamed() {
        List<Promotion> promotions = List.of(new MultiBuy("three-for-five", "soda", 3, 500));

        PricedCart.Line line =
                price(promotions, List.of(line(1, "soda", 199, 2)), 0).lines().getFirst();

        assertThat(line.promotionId()).isNull();
        assertThat(line.promotionCents()).isZero();
    }

    @ParameterizedTest(name = "{0} units save {1}")
    @CsvSource({"2, 0", "3, 97", "5, 97", "6, 194"})
    void aMultiBuyCountsFullGroups(int quantity, long savingCents) {
        assertThat(new MultiBuy("m", "soda", 3, 500).savingCents(199, quantity)).isEqualTo(savingCents);
    }

    @Test
    void aGroupPriceAboveTheUsualPriceSavesNothing() {
        assertThat(new MultiBuy("m", "soda", 3, 700).savingCents(199, 3)).isZero();
    }

    @Test
    void aRewardLowersTheTaxablePriceOfEveryLineInProportion() {
        PricedCart cart = price(List.of(), List.of(line(1, "mug", 3_000, 1), line(2, "pen", 1_000, 1)), 500);

        assertThat(cart.lines()).extracting(PricedCart.Line::rewardCents).containsExactly(375L, 125L);
        assertThat(cart.netCents()).isEqualTo(3_500);
        assertThat(cart.taxCents()).isEqualTo(311);
    }

    @Test
    void aRewardAboveTheCartIsNotPaidOut() {
        PricedCart cart = price(List.of(), List.of(line(1, "pen", 300, 1)), 500);

        assertThat(cart.lines().getFirst().rewardCents()).isEqualTo(300);
        assertThat(cart.totalCents()).isZero();
    }

    @Test
    void everythingAboutALineIsReported() {
        PricedCart cart =
                price(List.of(new PercentOff("half", "mug", 500_000)), List.of(line(7, "mug", 1_000, 2)), 100);

        assertThat(cart.lines()).containsExactly(new PricedCart.Line(7, "mug", 2, 1_000, "half", 1_000, 100, 900, 80));
    }

    @Test
    void refusesCartsItCannotPrice() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> price(List.of(), List.of(), 0))
                .withMessage("The cart is empty");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> price(List.of(), List.of(line(1, "pen", 1, 1), line(1, "mug", 1, 1)), 0))
                .withMessage("Two lines have number 1");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> price(List.of(), List.of(line(1, "pen", 1, 1), line(2, "pen", 1, 1)), 0))
                .withMessage("Product pen is on two lines");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> price(List.of(), List.of(line(1, "pen", 1, 1)), -1))
                .withMessage("A reward of -1 cents");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> price(List.of(), List.of(new CartLine(1, "wine", "alcohol", 1, 1)), 0))
                .withMessage("No tax rate for category alcohol");
    }

    @ParameterizedTest(name = "price {0}, quantity {1}")
    @CsvSource({"-1, 1", "100000001, 1", "1, 0", "1, 10001"})
    void refusesLinesOutsideTheLimits(long unitPriceCents, int quantity) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> line(3, "pen", unitPriceCents, quantity))
                .withMessageStartingWith("Line 3");
    }

    @Test
    void pricesTheLargestCartAndRefusesTheNextCent() {
        PricedCart largest = Pricing.price(
                new PriceBook(List.of(), Map.of("general", 1_000_000)), List.of(line(1, "pen", 10_000, 10_000)), 0);

        assertThat(largest.netCents()).isEqualTo(Pricing.MAX_CART_CENTS);
        assertThat(largest.taxCents()).isEqualTo(Pricing.MAX_CART_CENTS);
        assertThat(line(1, "pen", 0, 1).grossCents()).isZero();
        assertThatIllegalArgumentException()
                .isThrownBy(() ->
                        price(List.of(), List.of(line(1, "house", Pricing.MAX_CART_CENTS, 1), line(2, "pen", 1, 1)), 0))
                .withMessage("The cart costs 100000001 cents, over the limit of 100000000");
    }

    @Test
    void refusesRulesThatMakeNoSense() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PercentOff("p", "pen", 0))
                .withMessageContaining("Promotion p");
        assertThatIllegalArgumentException().isThrownBy(() -> new PercentOff("p", "pen", 1_000_001));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MultiBuy("m", "pen", 1, 100))
                .withMessageContaining("group of 1");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MultiBuy("m", "pen", 2, -1))
                .withMessageContaining("negative");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PriceBook(List.of(), Map.of("general", -1)))
                .withMessageContaining("general");
        assertThatIllegalArgumentException().isThrownBy(() -> new PriceBook(List.of(), Map.of("general", 1_000_001)));
    }

    @Test
    void acceptsRulesAtTheLimits() {
        assertThat(new PercentOff("p", "pen", 1_000_000).savingCents(199, 2)).isEqualTo(398);
        assertThat(new PercentOff("p", "pen", 1).savingCents(500_000, 1)).isEqualTo(1);
        assertThat(new MultiBuy("m", "pen", 2, 0).savingCents(199, 2)).isEqualTo(398);
        assertThat(new PriceBook(List.of(), Map.of("general", 1_000_000)).taxRate("general"))
                .isEqualTo(1_000_000);
    }

    private static PricedCart price(List<Promotion> promotions, List<CartLine> lines, long rewardCents) {
        return Pricing.price(new PriceBook(promotions, NEW_YORK), lines, rewardCents);
    }

    private static CartLine line(int lineNo, String productId, long unitPriceCents, int quantity) {
        return new CartLine(lineNo, productId, "general", unitPriceCents, quantity);
    }
}
