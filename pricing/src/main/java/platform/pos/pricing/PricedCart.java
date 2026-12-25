package platform.pos.pricing;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the customer pays. {@code net} is after promotions and rewards and before tax.
 *
 * <p>The lines add up to the totals exactly, and so do the taxes.
 */
public record PricedCart(List<Line> lines, List<Tax> taxes, long netCents, long taxCents) {

    public PricedCart {
        lines = List.copyOf(lines);
        taxes = List.copyOf(taxes);
    }

    public long totalCents() {
        return netCents + taxCents;
    }

    public record Line(
            int lineNo,
            String productId,
            int quantity,
            long unitPriceCents,
            @Nullable String promotionId,
            long promotionCents,
            long rewardCents,
            long netCents,
            long taxCents) {}

    /** One tax category of the sale. The tax is rounded here, once, and only then shared out over the lines. */
    public record Tax(String taxCategory, int rateMillionths, long taxableCents, long taxCents) {}
}
