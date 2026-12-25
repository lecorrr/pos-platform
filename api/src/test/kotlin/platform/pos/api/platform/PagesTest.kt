package platform.pos.api.platform

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import java.util.Base64

class PagesTest : ApiTest() {
    @Test
    fun `settlements and discrepancies are paged, the latest first`() {
        val shop = Shop(http)
        val settlements = List(5) {
            shop.owner.post("/settlements", mapOf("fileName" to "$it.csv", "sizeBytes" to 100))["settlementId"]
        }
        val till = shop.till()
        till.send(List(5) { till.entry("GIFT_CARD_SOLD", mapOf("amountCents" to 5000)) })

        assertThat(shop.owner.everyPage("/settlements?limit=2").map { it["settlementId"] })
            .isEqualTo(settlements.reversed())
        assertThat(shop.owner.everyPage("/discrepancies?limit=2").map { it["detail"].asString().substringBefore(":") })
            .containsExactlyElementsOf((5 downTo 1).map { "GIFT_CARD_SOLD number $it" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["products", "sales", "shifts", "settlements", "discrepancies"])
    fun `a cursor that no page gave out is refused`(list: String) {
        val shop = Shop(http)
        val madeUp = listOf("nonsense") + listOf("", "x", "x\ny", "x\ny\nz").map(::cursor)

        val statuses = madeUp.associateWith {
            shop.owner.get("/$list?from=2026-12-01&to=2026-12-01&after=$it").status
        }

        assertThat(statuses.values).describedAs("$statuses").containsOnly(400)
    }

    private fun cursor(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
}
