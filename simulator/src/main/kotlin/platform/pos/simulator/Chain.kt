package platform.pos.simulator

import kotlinx.coroutines.delay
import platform.pos.simulator.contract.CashRoundingDto
import platform.pos.simulator.contract.ProductInputDto
import platform.pos.simulator.contract.PromotionKindDto
import platform.pos.simulator.contract.PromotionRequestDto
import platform.pos.simulator.contract.StoreRequestDto
import platform.pos.simulator.contract.StoreTaxesDto
import platform.pos.simulator.contract.TaxCategoryDto
import platform.pos.simulator.contract.TaxRateDto
import java.io.IOException
import kotlin.random.Random
import kotlin.time.Duration

/** A small chain of stores with real tax rates, and an owner who cannot leave the prices alone. */
class Chain(private val office: Office, private val random: Random) {
    private class Branch(
        val name: String,
        val address: String,
        val timeZone: String,
        val cashRounding: CashRoundingDto,
        vararg val rates: Pair<String, Int>,
    )

    data class Store(val storeId: String, val name: String)

    /** @return the stores */
    suspend fun open(stores: Int, runName: String): List<Store> {
        office.saveProducts(PRODUCTS)
        return List(stores) { index ->
            val branch = BRANCHES[index % BRANCHES.size]
            // Brooklyn, Hoboken, Austin, Brooklyn 2 and so on.
            val number = index / BRANCHES.size + 1
            val name = listOf(branch.name, if (number > 1) "$number" else "", runName)
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            val request = StoreRequestDto(name, branch.address, branch.timeZone, branch.cashRounding)
            val store = office.createStore(request)
            office.setTaxes(store.storeId, taxes(branch.rates.toList()))
            Store(store.storeId, name)
        }
    }

    private fun taxes(rates: List<Pair<String, Int>>) = StoreTaxesDto(
        listOf(
            TaxCategoryDto("general", rates.map { (jurisdiction, rate) -> TaxRateDto(jurisdiction, rate) }),
            TaxCategoryDto("groceries", emptyList()),
        ),
    )

    /** Changes prices and promotions every now and then, until it is cancelled. */
    suspend fun keepChangingPrices(pause: Duration) {
        while (true) {
            delay(pause)
            try {
                changePrices(pause)
            } catch (_: OfficeFailed) {
                // The server is having a bad moment. The owner tries again later, as people do.
            } catch (_: IOException) {
                // Or nobody can reach it.
            }
        }
    }

    private suspend fun changePrices(pause: Duration) {
        val some = PRODUCTS.shuffled(random).take(3)
        // Up or down by up to a tenth, from the price it had at first.
        office.saveProducts(some.map { it.copy(priceCents = it.priceCents * random.nextLong(90, 111) / 100) })
        val percentOff = PromotionRequestDto(
            office.productId(some.first().sku),
            "Today only",
            PromotionKindDto.PERCENT_OFF,
            rateMillionths = 150_000,
        )
        val promotion = office.startPromotion(percentOff)
        delay(pause)
        office.endPromotion(promotion.promotionId)
    }

    /** Three for the price of two, for as long as the chain exists. */
    suspend fun startPromotions() {
        for (product in PRODUCTS.filter { it.sku in setOf("SOAP-OAT", "TEA-MINT") }) {
            val threeForTwo = PromotionRequestDto(
                office.productId(product.sku),
                "3 for 2",
                PromotionKindDto.MULTI_BUY,
                groupSize = 3,
                groupPriceCents = 2 * product.priceCents,
            )
            office.startPromotion(threeForTwo)
        }
    }

    companion object {
        /** The rates of late 2026. */
        private val BRANCHES = listOf(
            Branch(
                "Brooklyn",
                "210 Atlantic Ave, Brooklyn, NY 11201",
                "America/New_York",
                CashRoundingDto.NONE,
                "New York State" to 40_000,
                "New York City" to 45_000,
                "Metropolitan Commuter District" to 3_750,
            ),
            Branch(
                "Hoboken",
                "88 Washington St, Hoboken, NJ 07030",
                "America/New_York",
                CashRoundingDto.NEAREST_NICKEL,
                "New Jersey" to 66_250,
            ),
            Branch(
                "Austin",
                "1100 S Congress Ave, Austin, TX 78704",
                "America/Chicago",
                CashRoundingDto.NEAREST_NICKEL,
                "Texas" to 62_500,
                "City of Austin" to 10_000,
                "Capital Metro" to 10_000,
            ),
        )

        val PRODUCTS = listOf(
            product("MUG-BLUE", "Stoneware mug, blue", 14_00),
            product("MUG-SAND", "Stoneware mug, sand", 14_00),
            product("BOWL-S", "Small bowl", 11_50),
            product("BOWL-L", "Serving bowl", 38_00),
            product("CANDLE-FIG", "Fig candle", 24_00),
            product("CANDLE-PINE", "Pine candle", 24_00),
            product("SOAP-OAT", "Oat soap", 7_25),
            product("TOWEL-TEA", "Linen tea towel", 16_00),
            product("THROW-WOOL", "Wool throw", 129_00),
            product("NOTE-A5", "Notebook A5", 12_75),
            product("PEN-GEL", "Gel pen", 2_49),
            product("CARD-BDAY", "Birthday card", 5_50),
            product("PLANT-S", "Small plant", 18_00),
            product("POT-TERRA", "Terracotta pot", 9_95),
            product("BAG-TOTE", "Canvas tote", 22_00),
            product("LAMP-DESK", "Desk lamp", 84_00),
            product("TEA-MINT", "Mint tea", 8_99, "groceries"),
            product("TEA-BLACK", "Black tea", 8_99, "groceries"),
            product("COFFEE-12", "Coffee beans, 12 oz", 17_49, "groceries"),
            product("HONEY-8", "Wildflower honey, 8 oz", 10_25, "groceries"),
            product("CHOC-DARK", "Dark chocolate", 4_79, "groceries"),
            product("JAM-FIG", "Fig jam", 7_99, "groceries"),
            product("SALT-SEA", "Sea salt", 6_49, "groceries"),
            product("PASTA-1", "Pasta, 1 lb", 3_89, "groceries"),
        )

        private fun product(sku: String, name: String, cents: Long, category: String = "general") =
            ProductInputDto(sku, name, category, cents)
    }
}
