package platform.pos.api.receipts

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Entry
import platform.pos.api.Shop
import platform.pos.api.TestAws
import platform.pos.api.totalCents
import platform.pos.shared.ReceiptMessage

/** What arrives in the queue of the function that makes the receipt pages. */
class ReceiptsTest : ApiTest() {
    private fun receiptOf(entry: Entry) = TestAws.receipt("${entry["receiptToken"]}")

    @Test
    fun `a receipt says what was bought, saved, taxed and paid`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val apples = shop.product("Apples", 450, taxCategory = "groceries")
        val half = mapOf("productId" to mug, "name" to "Half", "kind" to "PERCENT_OFF", "rateMillionths" to 500_000)
        shop.owner.post("/promotions", half)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 2, apples to 1)

        till.hand(sale)

        val receipt = receiptOf(sale)
        assertThat(receipt.kind).isEqualTo(ReceiptMessage.Kind.SALE)
        assertThat(receipt.merchantId).isEqualTo("${shop.merchantId}")
        assertThat(receipt.merchantName).isEqualTo("Hudson Outfitters")
        assertThat(receipt.storeAddress).isEqualTo("210 Atlantic Ave, Brooklyn, NY 11201")
        assertThat(receipt.timeZone).isEqualTo("America/New_York")
        assertThat(receipt.lines).containsExactly(
            ReceiptMessage.Line("Mug", 2, unitPriceCents = 1000, savedCents = 1000, netCents = 1000),
            ReceiptMessage.Line("Apples", 1, unitPriceCents = 450, savedCents = 0, netCents = 450),
        )
        assertThat(receipt.taxes).describedAs("nothing about groceries, which have none")
            .containsExactly(ReceiptMessage.Tax(88_750, 89))
        assertThat(receipt.tenders).containsExactly(ReceiptMessage.Tender("Visa ending in 4242", sale.totalCents))
    }

    @Test
    fun `the receipt of a refund waits for the sale, because the names are there`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val offline = shop.till().loadPrices()
        val sale = offline.sale(mug to 2)
        val other = shop.till()
        val refund = other.refund(sale, 1 to 1, cash = true)

        other.hand(refund)
        offline.hand(sale)

        val receipt = receiptOf(refund)
        assertThat(receipt.kind).isEqualTo(ReceiptMessage.Kind.REFUND)
        assertThat(receipt.lines).containsExactly(
            ReceiptMessage.Line("Mug", 1, unitPriceCents = null, savedCents = 0, netCents = 1000),
        )
        assertThat(receipt.taxes).containsExactly(ReceiptMessage.Tax(88_750, refund["taxCents"] as Long))
        assertThat(
            receipt.tenders,
        ).describedAs("what went back").containsExactly(ReceiptMessage.Tender("Cash", refund.totalCents))
    }
}
