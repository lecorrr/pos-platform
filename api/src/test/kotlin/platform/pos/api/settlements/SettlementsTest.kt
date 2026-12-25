package platform.pos.api.settlements

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestAws
import platform.pos.api.settled
import platform.pos.api.upload

/** Files go the real way: a presigned address, the bucket, a message of S3 in the queue, and the listener. */
class SettlementsTest : ApiTest() {
    @Test
    fun `a file counts once, whatever it is called`() {
        val shop = Shop(http)
        val lines = listOf(settled("pay_000001", 1000, "2026-12-01"))
        shop.upload(lines, "first.csv")

        val again = shop.upload(lines, "copy.csv")
        val overlapping = shop.upload(lines + settled("pay_000002", 500, "2026-12-01"))

        assertThat(again["state"].asString()).isEqualTo("REJECTED")
        assertThat(again["rejection"].asString()).isEqualTo("This file was imported before, as first.csv")
        assertThat(overlapping["rejection"].asString()).isEqualTo("Paid out in another file already: pay_000001")
    }

    @Test
    fun `a file that makes no sense is rejected with the reason`() {
        val shop = Shop(http)

        val settlement = shop.upload(listOf("pay_000001,yesterday,1.00,0.10"))

        assertThat(settlement["state"].asString()).isEqualTo("REJECTED")
        assertThat(settlement["rejection"].asString()).startsWith("Line 2: 'yesterday' is no day")
    }

    @Test
    fun `a file that is no text at all is rejected too`() {
        val shop = Shop(http)

        val settlement = shop.upload(listOf("\u0000".repeat(10_000) + ",2026-12-01,1.00,0.10"))

        assertThat(settlement["state"].asString()).isEqualTo("REJECTED")
        assertThat(settlement["rejection"].asString()).startsWith("Line 2: '\uFFFD").hasSizeLessThan(100)
    }

    @Test
    fun `messages about other objects are ignored`() {
        val shop = Shop(http)
        TestAws.s3.putObject({
            it.bucket(TestAws.SETTLEMENTS_BUCKET).key("settlements/readme.txt")
        }, TestAws.content("Hello"))
        TestAws.sqs.sendMessage {
            it.queueUrl(TestAws.queueUrl(TestAws.SETTLEMENTS_QUEUE)).messageBody("""{"Event":"s3:TestEvent"}""")
        }

        // Whatever is behind them in the queue still gets its turn.
        assertThat(
            shop.upload(listOf(settled("pay_000001", 1000, "2026-12-01")))["state"].asString(),
        ).isEqualTo("IMPORTED")
        TestAws.eventually { "done".takeIf { TestAws.waiting(TestAws.SETTLEMENTS_QUEUE) == 0 } }
    }
}
