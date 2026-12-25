package platform.pos.shared

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ReceiptMessageTest {
    @Test
    fun `reads what a version 1 API sent`() {
        val text = javaClass.getResource("/receipt-message-v1.json")!!.readText()

        val message = ReceiptMessage.fromJson(text)

        assertThat(message.kind).isEqualTo(ReceiptMessage.Kind.SALE)
        assertThat(message.lines).containsExactly(ReceiptMessage.Line("Trail Mix 12 oz", 2, 799, 160, 1438))
        assertThat(message.taxes).containsExactly(ReceiptMessage.Tax(88_750, 128))
        assertThat(message.tenders.sumOf { it.amountCents })
            .isEqualTo(message.netCents + message.taxCents + message.cashRoundingCents)
    }

    @Test
    fun `ignores fields that only a newer API knows`() {
        val text =
            javaClass
                .getResource(
                    "/receipt-message-v1.json",
                )!!
                .readText()
                .replaceFirst("{", """{"language": "es",""")

        assertThat(ReceiptMessage.fromJson(text).storeName).isEqualTo("Brooklyn")
    }

    @Test
    fun `comes back the same after a trip through the queue`() {
        val message = ReceiptMessage.fromJson(javaClass.getResource("/receipt-message-v1.json")!!.readText())

        assertThat(ReceiptMessage.fromJson(message.toJson())).isEqualTo(message)
    }
}
