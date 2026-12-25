package platform.pos.functions.receipts

import com.amazonaws.services.lambda.runtime.ClientContext
import com.amazonaws.services.lambda.runtime.CognitoIdentity
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.LambdaLogger
import com.amazonaws.services.lambda.runtime.events.SQSEvent
import com.amazonaws.services.lambda.runtime.events.SQSEvent.SQSMessage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.shared.ReceiptMessage

class ReceiptsHandlerTest {
    private val stored = mutableMapOf<String, String>()
    private val context = FakeContext()

    private val sale = ReceiptMessage(
        merchantId = "m1",
        receiptToken = "t1",
        kind = ReceiptMessage.Kind.SALE,
        merchantName = "Hudson & Sons",
        storeName = "Brooklyn",
        storeAddress = "210 Atlantic Ave",
        timeZone = "America/New_York",
        occurredAt = "2026-12-02T03:30:00Z",
        registerName = "Front",
        lines = listOf(
            ReceiptMessage.Line("<script>alert(1)</script>", 2, 123_456, 0, 246_912),
            ReceiptMessage.Line("Mug", 1, 1000, 500, 500),
        ),
        netCents = 247_412,
        taxes = listOf(ReceiptMessage.Tax(88_750, 21_958)),
        taxCents = 21_958,
        cashRoundingCents = 0,
        tenders = listOf(ReceiptMessage.Tender("Visa ending in 4242", 269_370)),
    )

    private fun handle(vararg bodies: String): List<String> {
        val records = bodies.mapIndexed { index, body ->
            SQSMessage().apply {
                messageId = "message-$index"
                setBody(body)
            }
        }
        val answer = ReceiptsHandler(stored::set).handleRequest(SQSEvent().apply { setRecords(records) }, context)
        return answer.batchItemFailures.map { it.itemIdentifier }
    }

    @Test
    fun `a page shows the sale in the words and the time of the store`() {
        assertThat(handle(sale.toJson())).isEmpty()

        assertThat(stored["receipts/m1/t1"])
            .startsWith("<!DOCTYPE html>")
            .contains("Hudson &amp; Sons", "December 1, 2026, 10:30 PM")
            .contains("2 × $1,234.56", "You saved $5.00")
            .contains("Sales tax 8.875%", "$219.58", "$2,693.70", "Visa ending in 4242")
            .doesNotContain("Rounded for cash")
    }

    @Test
    fun `whatever a product is called, the page runs no script`() {
        handle(sale.toJson())

        assertThat(stored.values.single()).contains("&lt;script&gt;").doesNotContain("<script")
    }

    @Test
    fun `a refund is no sale`() {
        val refund = sale.copy(
            kind = ReceiptMessage.Kind.REFUND,
            lines = listOf(ReceiptMessage.Line("Mug", 1, null, 0, 500)),
            cashRoundingCents = -2,
            tenders = listOf(ReceiptMessage.Tender("Cash", 540)),
        )

        handle(refund.toJson())

        assertThat(stored.values.single())
            .contains("Refund from Hudson", "1 returned", "Rounded for cash", "-$0.02", "Refunded")
            .doesNotContain("Thank you", ">Total<")
    }

    @Test
    fun `one bad message does not hold up the others, and is not quoted in the log`() {
        val failed = handle(sale.toJson(), """{"receiptToken": "secret"}""", sale.copy(receiptToken = "t2").toJson())

        assertThat(failed).containsExactly("message-1")
        assertThat(stored).containsOnlyKeys("receipts/m1/t1", "receipts/m1/t2")
        assertThat(context.log).contains("message-1").doesNotContain("secret")
    }

    private class FakeContext : Context {
        val log = StringBuilder()

        override fun getLogger() = object : LambdaLogger {
            override fun log(message: String) {
                log.append(message)
            }

            override fun log(message: ByteArray) = log(String(message))
        }

        override fun getAwsRequestId() = "request"
        override fun getLogGroupName() = "group"
        override fun getLogStreamName() = "stream"
        override fun getFunctionName() = "receipts"
        override fun getFunctionVersion() = "1"
        override fun getInvokedFunctionArn() = "arn"
        override fun getIdentity(): CognitoIdentity? = null
        override fun getClientContext(): ClientContext? = null
        override fun getRemainingTimeInMillis() = 1000
        override fun getMemoryLimitInMB() = 512
    }
}
