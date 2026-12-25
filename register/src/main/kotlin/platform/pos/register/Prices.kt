package platform.pos.register

import kotlinx.serialization.Serializable
import platform.pos.pricing.CartLine
import platform.pos.pricing.PriceBook
import platform.pos.pricing.PricedCart
import platform.pos.pricing.Pricing
import platform.pos.pricing.Promotion
import platform.pos.register.contract.PriceBookChangesDto
import platform.pos.register.contract.PricedProductDto
import platform.pos.register.contract.PromotionDto
import platform.pos.register.contract.PromotionKindDto

/** The prices, promotions and taxes of the store at one version. */
@Serializable
data class Prices(
    val version: Long = 0,
    val products: Map<String, PricedProductDto> = emptyMap(),
    val promotions: Map<String, PromotionDto> = emptyMap(),
    val taxRates: Map<String, Int> = emptyMap(),
) {
    fun with(changes: PriceBookChangesDto): Prices {
        val old = if (changes.complete) Prices() else this
        return Prices(
            version = changes.version,
            products = old.products - changes.retiredProductIds.toSet() + changes.products.associateBy { it.productId },
            promotions = old.promotions - changes.retiredPromotionIds.toSet() +
                changes.promotions.associateBy { it.promotionId },
            // The server sends either all of them or, when nothing at all has changed, none.
            taxRates = changes.taxCategories.associate { it.name to it.rateMillionths }.ifEmpty { old.taxRates },
        )
    }
}

/** What a customer wants to buy. The prices are those of the moment the cart was started, also if new ones arrive. */
class Cart(private val prices: Prices) {
    private val quantities = LinkedHashMap<PricedProductDto, Int>()

    val priceBookVersion: Long get() = prices.version

    /** @param code barcode or article number */
    fun add(code: String, quantity: Int = 1): PricedProductDto {
        val product =
            prices.products.values.firstOrNull { it.barcode == code || it.sku.equals(code, ignoreCase = true) }
                ?: throw NotPossible("Nothing here has the code $code")
        // One line per product. Two would each miss the group of a "3 for $5".
        val sum = (quantities[product] ?: 0) + quantity
        if (quantity < 1 || sum > CartLine.MAX_QUANTITY) throw NotPossible("$sum pieces of ${product.name}")
        if (product !in quantities && quantities.size == MAX_LINES) {
            throw NotPossible("A receipt has $MAX_LINES lines")
        }
        quantities[product] = sum
        return product
    }

    /** The names, by the number of the line. */
    fun names(): Map<Int, String> =
        quantities.keys.withIndex().associate { (index, product) -> index + 1 to product.name }

    fun price(rewardCents: Long = 0): PricedCart {
        val lines = quantities.entries.mapIndexed { index, (product, quantity) ->
            CartLine(index + 1, product.productId, product.taxCategory, product.priceCents, quantity)
        }
        return try {
            Pricing.price(PriceBook(prices.promotions.values.map { it.toRule() }, prices.taxRates), lines, rewardCents)
        } catch (problem: IllegalArgumentException) {
            throw NotPossible(problem.message.orEmpty())
        }
    }

    private fun PromotionDto.toRule(): Promotion = when (kind) {
        PromotionKindDto.PERCENT_OFF -> Promotion.PercentOff(promotionId, productId, needed(rateMillionths))

        PromotionKindDto.MULTI_BUY ->
            Promotion.MultiBuy(promotionId, productId, needed(groupSize), needed(groupPriceCents))
    }

    private fun <T : Any> PromotionDto.needed(value: T?): T = checkNotNull(value) { "Promotion $name is incomplete" }

    private companion object {
        /** The limit of the contract. */
        const val MAX_LINES = 500
    }
}
