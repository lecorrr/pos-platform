package platform.pos.pricing;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The rules of one store at one version of its catalogue.
 *
 * @param taxRateMillionths per tax category, the rates of all jurisdictions added up. A category that is exempt has
 *     rate 0; one that is missing is a mistake, not an exemption.
 */
public record PriceBook(List<Promotion> promotions, Map<String, Integer> taxRateMillionths) {

    public PriceBook {
        promotions = List.copyOf(promotions);
        taxRateMillionths = Map.copyOf(taxRateMillionths);
        taxRateMillionths.forEach((category, rate) -> {
            if (rate < 0 || rate > Cents.MILLION) {
                throw new IllegalArgumentException(
                        "Tax category " + category + " has a rate of " + rate + " millionths");
            }
        });
    }

    Optional<Promotion> bestPromotion(CartLine line) {
        // Between equals the smaller id wins, so that register and server name the same one.
        return promotions.stream()
                .filter(promotion -> promotion.productId().equals(line.productId()))
                .filter(promotion -> saving(promotion, line) > 0)
                .min(Comparator.comparingLong((Promotion promotion) -> -saving(promotion, line))
                        .thenComparing(Promotion::id));
    }

    int taxRate(String taxCategory) {
        Integer rate = taxRateMillionths.get(taxCategory);
        if (rate == null) {
            throw new IllegalArgumentException("No tax rate for category " + taxCategory);
        }
        return rate;
    }

    static long saving(Promotion promotion, CartLine line) {
        return promotion.savingCents(line.unitPriceCents(), line.quantity());
    }
}
