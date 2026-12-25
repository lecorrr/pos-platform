package platform.pos.api

import platform.pos.pricing.CartLine
import platform.pos.pricing.PriceBook
import platform.pos.pricing.Pricing
import platform.pos.pricing.Promotion
import platform.pos.pricing.RefundShare
import tools.jackson.databind.JsonNode
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

/** An entry of a journal, before it is sent. */
class Entry(val seq: Long, val kind: String, val occurredAt: Instant, val content: Map<String, Any?>) {
    fun with(vararg changes: Pair<String, Any?>) = Entry(seq, kind, occurredAt, content + changes)

    fun without(name: String) = Entry(seq, kind, occurredAt, content - name)

    fun at(moment: String) = Entry(seq, kind, Instant.parse(moment), content)

    fun json() = mapOf("seq" to seq, "kind" to kind, "occurredAt" to occurredAt.toString(), "content" to content)

    operator fun get(name: String) = content[name]
}

/** Writes a journal as a till does, and hands over whatever a test tells it to. */
class TestTill(val api: TestHttp.Till, val registerId: String) {
    val shiftId = "${UUID.randomUUID()}"
    private var lastSeq = 0L
    private var version = 0L
    private var prices = emptyMap<String, JsonNode>()
    private var rules = PriceBook(emptyList(), emptyMap())

    fun loadPrices(): TestTill = apply {
        val book = api.get("/price-book?since=0")
        version = book["version"].asLong()
        prices = book["products"].values().associateBy { it["productId"].asString() }
        rules = PriceBook(
            book["promotions"].values().map(::promotion),
            book["taxCategories"].values().associate { it["name"].asString() to it["rateMillionths"].asInt() },
        )
    }

    private fun promotion(node: JsonNode): Promotion {
        val id = node["promotionId"].asString()
        val product = node["productId"].asString()
        return when (node["kind"].asString()) {
            "PERCENT_OFF" -> Promotion.PercentOff(id, product, node["rateMillionths"].asInt())
            else -> Promotion.MultiBuy(id, product, node["groupSize"].asInt(), node["groupPriceCents"].asLong())
        }
    }

    fun entry(kind: String, content: Map<String, Any?>) = Entry(++lastSeq, kind, Instant.now(), content)

    fun openShift(floatCents: Long = 10_000) =
        entry("SHIFT_OPENED", mapOf("shiftId" to shiftId, "cashier" to "Ana", "floatCents" to floatCents))

    fun moveCash(amountCents: Long) = entry(
        "CASH_MOVED",
        mapOf("shiftId" to shiftId, "cashier" to "Ana", "amountCents" to amountCents, "reason" to "Bank"),
    )

    fun closeShift(countedCents: Long) =
        entry("SHIFT_CLOSED", mapOf("shiftId" to shiftId, "cashier" to "Ana", "countedCents" to countedCents))

    fun sale(
        vararg items: Pair<String, Int>,
        cash: Boolean = false,
        rewardCents: Long = 0,
        memberId: String? = null,
        redemptionId: String? = null,
    ): Entry {
        val cart = items.mapIndexed { index, (productId, quantity) ->
            val product = prices.getValue(productId)
            CartLine(index + 1, productId, product["taxCategory"].asString(), product["priceCents"].asLong(), quantity)
        }
        val priced = Pricing.price(rules, cart, rewardCents)
        val content = mapOf(
            "saleId" to "${UUID.randomUUID()}",
            "shiftId" to shiftId,
            "cashier" to "Ana",
            "priceBookVersion" to version,
            "memberId" to memberId,
            "redemptionId" to redemptionId,
            "rewardCents" to priced.lines.sumOf { it.rewardCents },
            "lines" to priced.lines.map {
                mapOf(
                    "lineNo" to it.lineNo,
                    "productId" to it.productId,
                    "quantity" to it.quantity,
                    "unitPriceCents" to it.unitPriceCents,
                    "promotionId" to it.promotionId,
                    "promotionCents" to it.promotionCents,
                    "rewardCents" to it.rewardCents,
                    "netCents" to it.netCents,
                    "taxCents" to it.taxCents,
                )
            },
            "netCents" to priced.netCents,
            "taxCents" to priced.taxCents,
            "cashRoundingCents" to 0,
            "tenders" to if (priced.totalCents() == 0L) emptyList() else listOf(tender(priced.totalCents(), cash)),
            "receiptToken" to receiptToken(),
        )
        return entry("SALE", content.filterValues { it != null })
    }

    /**
     * @param quantities how many of which line
     * @param refundedBefore how many of each of these lines the till believes to be refunded already
     */
    fun refund(sale: Entry, vararg quantities: Pair<Int, Int>, refundedBefore: Int = 0, cash: Boolean = false): Entry {
        @Suppress("UNCHECKED_CAST")
        val sold = (sale["lines"] as List<Map<String, Any?>>).associateBy { it["lineNo"] }
        val lines = quantities.map { (lineNo, quantity) ->
            val line = sold.getValue(lineNo)
            val share = RefundShare.of(
                line["netCents"] as Long,
                line["taxCents"] as Long,
                line["quantity"] as Int,
                refundedBefore,
                quantity,
            )
            mapOf(
                "lineNo" to lineNo,
                "quantity" to quantity,
                "netCents" to share.netCents,
                "taxCents" to share.taxCents,
            )
        }
        val net = lines.sumOf { it["netCents"] as Long }
        val tax = lines.sumOf { it["taxCents"] as Long }
        val content = mapOf(
            "refundId" to "${UUID.randomUUID()}",
            "shiftId" to shiftId,
            "cashier" to "Ana",
            "saleId" to sale["saleId"],
            "lines" to lines,
            "netCents" to net,
            "taxCents" to tax,
            "cashRoundingCents" to 0,
            "tenders" to listOf(tender(net + tax, cash)),
            "receiptToken" to receiptToken(),
        )
        return entry("REFUND", content)
    }

    fun send(vararg entries: Entry): TestHttp.Answer = send(entries.toList())

    fun send(entries: List<Entry>): TestHttp.Answer =
        api.post("/journal", mapOf("entries" to entries.map { it.json() }))

    /** For entries that have to be fine. */
    fun hand(vararg entries: Entry): TestTill = apply {
        val answer = send(*entries)
        check(answer.status == 200 && answer["quarantined"].isEmpty) { "The server did not like it: ${answer.body}" }
    }

    companion object {
        private val random = SecureRandom()

        fun receiptToken() = String(CharArray(26) { "abcdefghijklmnopqrstuvwxyz234567"[random.nextInt(32)] })

        fun tender(
            amountCents: Long,
            cash: Boolean = false,
            ref: String = "pay_${UUID.randomUUID()}",
        ): Map<String, Any> = if (cash) {
            mapOf("kind" to "CASH", "amountCents" to amountCents)
        } else {
            val card = mapOf("processorRef" to ref, "brand" to "visa", "last4" to "4242")
            mapOf("kind" to "CARD", "amountCents" to amountCents, "card" to card)
        }
    }
}

/** The reference of the card payment in a sale or refund. */
val Entry.processorRef: String
    get() {
        val tender = (content["tenders"] as List<*>).single() as Map<*, *>
        return (tender["card"] as Map<*, *>)["processorRef"] as String
    }

/** What the customer paid, or got back. */
val Entry.totalCents: Long get() = content["netCents"] as Long + content["taxCents"] as Long
