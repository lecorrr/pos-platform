package platform.pos.simulator

import platform.pos.simulator.contract.CashRoundingDto
import platform.pos.simulator.contract.ProductInputDto
import platform.pos.simulator.contract.StoreRequestDto
import platform.pos.simulator.contract.StoreTaxesDto
import platform.pos.simulator.contract.TaxCategoryDto
import platform.pos.simulator.contract.TaxRateDto

/** A small chain of stores with real tax rates. */
class Chain(private val office: Office) {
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
