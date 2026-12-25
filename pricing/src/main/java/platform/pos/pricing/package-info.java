/**
 * What a sale costs: promotions, loyalty rewards, sales tax, refunds, cash rounding.
 *
 * <p>The register and the server run this same code, so a price the customer saw offline can be checked later
 * to the cent. It knows nothing of files, databases, HTTP or the clock.
 *
 * <p>Money is whole cents in a {@code long}. Rates are millionths in an {@code int}: 8.875% is 88_750.
 */
@NullMarked
package platform.pos.pricing;

import org.jspecify.annotations.NullMarked;
