package platform.pos.api.journal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Entry
import platform.pos.api.Shop
import platform.pos.schema.TestDatabase
import platform.pos.schema.column
import java.util.UUID
import java.util.concurrent.Executors

class JournalTest : ApiTest() {
    @Test
    fun `entries are stored in order, and the till learns how far the server is`() {
        val shop = Shop(http)
        val till = shop.till()

        val answer = till.send(till.openShift(), till.moveCash(500), till.closeShift(10_500))

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["lastSeq"].asLong()).isEqualTo(3)
        assertThat(answer["quarantined"]).isEmpty()
        assertThat(till.api.get("/state")["lastSeq"].asLong()).isEqualTo(3)
    }

    @Test
    fun `sending again changes nothing`() {
        val shop = Shop(http)
        val till = shop.till()
        val open = till.openShift()
        val move = till.moveCash(500)
        val close = till.closeShift(10_500)
        till.hand(open, move)

        // The answer got lost, and meanwhile there is one more.
        assertThat(till.send(open, move).status).isEqualTo(200)
        assertThat(till.send(open, move, close)["lastSeq"].asLong()).isEqualTo(3)

        assertThat(count(shop, "journal_entries")).isEqualTo(3)
        assertThat(count(shop, "cash_movements")).isEqualTo(1)
    }

    @Test
    fun `a gap is refused with the number that is missing`() {
        val shop = Shop(http)
        val till = shop.till()
        val open = till.openShift()
        till.moveCash(500)
        val close = till.closeShift(10_500)
        till.hand(open)

        val answer = till.send(close)

        assertThat(answer.status).isEqualTo(409)
        assertThat(answer.code).isEqualTo("journal-gap")
        assertThat(answer["expectedSeq"].asLong()).isEqualTo(2)
        assertThat(count(shop, "journal_entries")).isEqualTo(1)
    }

    @Test
    fun `another entry with a used number means two tills share one identity`() {
        val shop = Shop(http)
        val till = shop.till()
        val open = till.openShift()
        till.hand(open)

        val answer = till.send(open.with("floatCents" to 20_000))

        assertThat(answer.status).isEqualTo(409)
        assertThat(answer.code).isEqualTo("journal-fork")
    }

    @Test
    fun `the order of the fields makes no other entry of it`() {
        val shop = Shop(http)
        val till = shop.till()
        val open = till.openShift()
        till.hand(open)

        val turned = Entry(open.seq, open.kind, open.occurredAt, open.content.toSortedMap(reverseOrder()))

        assertThat(till.send(turned).status).isEqualTo(200)
    }

    @Test
    fun `numbers inside a batch have no holes`() {
        val shop = Shop(http)
        val till = shop.till()
        val open = till.openShift()
        till.moveCash(1)

        assertThat(till.send(open, till.moveCash(2)).status).isEqualTo(400)
        assertThat(count(shop, "journal_entries")).isZero()
    }

    @Test
    fun `an entry that cannot be used is kept and does not hold up the others`() {
        val shop = Shop(http)
        val till = shop.till()

        val answer = till.send(
            till.openShift(),
            till.entry("GIFT_CARD_SOLD", mapOf("amountCents" to 5000)),
            till.entry("CASH_MOVED", mapOf("shiftId" to "no uuid")),
            till.moveCash(0),
            till.closeShift(10_000),
        )

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["lastSeq"].asLong()).isEqualTo(5)
        assertThat(answer["quarantined"].values().map { it["seq"].asLong() }).containsExactly(2, 3, 4)
        assertThat(count(shop, "shifts WHERE closed_at IS NOT NULL")).isEqualTo(1)
        assertThat(shop.discrepancies().map { it["kind"].asString() }).hasSize(3).containsOnly("QUARANTINED_ENTRY")
        assertThat(shop.discrepancies().map { it["detail"].asString() })
            .anyMatch { it == "GIFT_CARD_SOLD number 2: This version of the server does not know this kind" }
    }

    @Test
    fun `a character that PostgreSQL cannot store does not hold up the till`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val odd = till.sale(mug to 1).with("cashier" to "A\u0000na", "x\u0000" to listOf("\u0000"))
        val next = till.sale(mug to 2)

        till.hand(odd, next)

        assertThat(till.send(odd, next).status).describedAs("the same again").isEqualTo(200)
        assertThat(count(shop, "sales WHERE cashier = 'A\uFFFDna'")).isEqualTo(1)
        assertThat(count(shop, "sales")).isEqualTo(2)
    }

    @Test
    fun `a batch is one to the till, however the server divides it around the refunds`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val giftCard = till.entry("GIFT_CARD_SOLD", mapOf("amountCents" to 5000))
        val sale = till.sale(mug to 2)
        val batch = arrayOf(
            giftCard,
            sale,
            till.refund(sale, 1 to 1),
            till.refund(sale, 1 to 1, refundedBefore = 1),
            till.moveCash(0),
        )

        val answers = List(2) { till.send(*batch) }

        for (answer in answers) {
            assertThat(answer["lastSeq"].asLong()).isEqualTo(5)
            assertThat(answer["quarantined"].values().map { it["seq"].asLong() }).containsExactly(1, 5)
        }
        assertThat(count(shop, "refunds")).isEqualTo(2)
        assertThat(count(shop, "journal_entries")).isEqualTo(5)
    }

    @Test
    fun `a failed entry leaves nothing behind`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val first = till.sale(mug to 1)
        // The sale and its lines are written before the payment turns out to be known already.
        val second = till.sale(mug to 1).with("tenders" to first["tenders"])

        val answer = till.send(first, second)

        assertThat(answer["quarantined"].single()["reason"].asString()).contains("tenders_processor_ref_once")
        assertThat(count(shop, "sales")).isEqualTo(1)
        assertThat(count(shop, "sale_lines")).isEqualTo(1)
    }

    @Test
    fun `an entry in quarantine can be tried again`() {
        val shop = Shop(http)
        val till = shop.till()
        // The shift is not known when it is closed.
        val close = till.closeShift(10_000)
        till.send(close)
        val problem = shop.discrepancies().single()["discrepancyId"].asString()

        assertThat(shop.owner.post("/discrepancies/$problem/retry")["closedAt"].isMissingNode).isTrue()
        assertThat(shop.discrepancies()).hasSize(1)

        till.hand(till.openShift())
        val answer = shop.owner.post("/discrepancies/$problem/retry")

        assertThat(answer["closingNote"].asString()).isEqualTo("It worked when it was tried again")
        assertThat(shop.discrepancies()).isEmpty()
        assertThat(count(shop, "journal_entries WHERE quarantine_reason IS NOT NULL")).isZero()
        assertThat(shop.owner.post("/discrepancies/$problem/retry").code).isEqualTo("not-in-quarantine")
    }

    @Test
    fun `the same batch at the same moment is stored once`() {
        val shop = Shop(http)
        val till = shop.till()
        val entries = listOf(till.openShift()) + List(20) { till.moveCash(100) }

        val answers = Executors.newCachedThreadPool().use { threads ->
            List(10) { threads.submit<Int> { till.send(entries).status } }.map { it.get() }
        }

        assertThat(answers).containsOnly(200)
        assertThat(count(shop, "journal_entries")).isEqualTo(21)
        assertThat(count(shop, "cash_movements")).isEqualTo(20)
        assertThat(shop.discrepancies()).isEmpty()
    }

    @Test
    fun `what a till sends cannot reach another merchant`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val other = Shop(http).till()
        val sale = shop.till().loadPrices().sale(mug to 1)

        val answer = other.send(sale)

        assertThat(answer["quarantined"].single()["reason"].asString()).contains("has no product")
        assertThat(count(shop, "sales")).isZero()
    }

    @Test
    fun `a member id that never existed does not stop the sale`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()

        till.hand(till.sale(mug to 1, memberId = "${UUID.randomUUID()}"))

        assertThat(count(shop, "sales")).isEqualTo(1)
        assertThat(count(shop, "point_movements")).isZero()
    }

    private fun count(shop: Shop, table: String): Int = TestDatabase.asMerchant(shop.merchantId) {
        it.column("SELECT count(*) FROM $table")
    }.single().toInt()
}
