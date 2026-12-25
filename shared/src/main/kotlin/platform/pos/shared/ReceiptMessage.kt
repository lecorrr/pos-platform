package platform.pos.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the API tells the receipts function through the queue. It holds everything that is printed, so the function
 * needs no database.
 *
 * During a release, old and new versions of both sides run at the same time. So a new field needs a default value, and
 * a field may only be removed once no version reads it any more. `ReceiptMessageTest` reads messages of older versions.
 */
@Serializable
data class ReceiptMessage(
    val merchantId: String,
    /** The random part of the receipt's address. The till chose it and has printed it already. */
    val receiptToken: String,
    val kind: Kind,
    val merchantName: String,
    val storeName: String,
    val storeAddress: String,
    val timeZone: String,
    /** ISO 8601, in UTC. */
    val occurredAt: String,
    val registerName: String,
    val lines: List<Line>,
    val netCents: Long,
    val taxes: List<Tax>,
    val taxCents: Long,
    val cashRoundingCents: Long,
    val tenders: List<Tender>,
) {
    enum class Kind { SALE, REFUND }

    @Serializable
    data class Line(
        val name: String,
        val quantity: Int,
        /** Null on a refund, which gives back a share of what was paid and not a price. */
        val unitPriceCents: Long?,
        val savedCents: Long,
        val netCents: Long,
    )

    @Serializable
    data class Tax(val rateMillionths: Int, val taxCents: Long)

    @Serializable
    data class Tender(val label: String, val amountCents: Long)

    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(text: String): ReceiptMessage = json.decodeFromString(text)
    }
}
