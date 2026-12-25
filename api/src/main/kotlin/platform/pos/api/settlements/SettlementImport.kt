package platform.pos.api.settlements

import io.awspring.cloud.sqs.annotation.SqsListener
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.platform.MerchantLock
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.json.JsonMapper
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Reads settlement files as soon as they are in the bucket. */
@Component
class SettlementImport(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val lock: MerchantLock,
    private val reconciliation: Reconciliation,
    private val s3: S3Client,
    private val json: JsonMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * A message of S3 about new objects. If this throws, the message comes again, and after a few times it goes to the
     * dead-letter queue, where an alarm waits. A file that makes no sense is no such case: the office sees why.
     */
    @SqsListener("\${pos.settlements.queue}")
    fun onUpload(message: String) {
        // S3 also sends a test message without records when the notification is set up.
        for (record in json.readTree(message).path("Records").values()) {
            val bucket = record.at("/s3/bucket/name").asString()
            val name = URLDecoder.decode(record.at("/s3/object/key").asString(), Charsets.UTF_8)
            val key = SettlementKey.parseOrNull(name)
            if (key == null) log.warn("Ignored {}, which is no settlement file", name) else import(bucket, key)
        }
    }

    private fun import(bucket: String, key: SettlementKey) {
        // The presigned address allows no more bytes than announced, so this fits into memory.
        val content = s3.getObjectAsBytes { it.bucket(bucket).key("$key") }.asByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(content)
        try {
            val file = SettlementFile.parse(String(content))
            requirePast(file.settledOn)
            transactions.write(key.merchantId) {
                if (!isWaiting(key.settlementId)) return@write
                lock.lockExclusive(key.merchantId)
                requireNew(file, hash)
                store(key, file, hash)
            }
        } catch (unusable: UnusableFile) {
            transactions.write(key.merchantId) { reject(key.settlementId, unusable.message) }
        }
    }

    /**
     * The latest day of all files says which payments should have come by now. After a wrong year, nobody would hear of a
     * missing one again. Where the processor is, it may be tomorrow already.
     */
    private fun requirePast(day: LocalDate) {
        if (day > LocalDate.now(clock).plusDays(1)) throw UnusableFile("$day is yet to come")
    }

    /** False when the message came twice. The row stays locked, so the second one waits for the first. */
    private fun isWaiting(settlementId: UUID): Boolean = db.sql(
        "SELECT state = 'WAITING' FROM settlements WHERE settlement_id = :settlement FOR UPDATE",
        "settlement" to settlementId,
    ).oneOrNull<Boolean>() ?: false

    /** No payment is paid out twice. If this file says so, one of the two is wrong, and a person has to say which. */
    private fun requireNew(file: SettlementFile, hash: ByteArray) {
        val sameFile = db.sql(
            "SELECT file_name FROM settlements WHERE state = 'IMPORTED' AND content_hash = :hash",
            "hash" to hash,
        ).oneOrNull<String>()
        if (sameFile != null) throw UnusableFile("This file was imported before, as $sameFile")

        val settledBefore = db.sql(
            """
            SELECT processor_ref FROM settled_payments WHERE processor_ref = ANY(:refs)
            ORDER BY processor_ref LIMIT 3
            """,
            "refs" to file.payments.map { it.processorRef }.toTypedArray(),
        ).all<String>()
        if (settledBefore.isNotEmpty()) {
            throw UnusableFile("Paid out in another file already: ${settledBefore.joinToString()}")
        }
    }

    private fun store(key: SettlementKey, file: SettlementFile, hash: ByteArray) {
        val refs = file.payments.map { it.processorRef }
        db.sql(
            """
            INSERT INTO settled_payments (merchant_id, settlement_id, processor_ref, amount_cents, fee_cents)
            SELECT :merchant, :settlement, processor_ref, amount, fee
            FROM unnest(:refs::text[], :amounts::bigint[], :fees::bigint[]) AS file(processor_ref, amount, fee)
            """,
            "merchant" to key.merchantId,
            "settlement" to key.settlementId,
            "refs" to refs.toTypedArray(),
            "amounts" to file.payments.map { it.amountCents }.toTypedArray(),
            "fees" to file.payments.map { it.feeCents }.toTypedArray(),
        ).update()
        db.sql(
            """
            UPDATE settlements SET state = 'IMPORTED', content_hash = :hash, settled_on = :day, payments = :payments,
                                   gross_cents = :gross, fee_cents = :fee
            WHERE settlement_id = :settlement
            """,
            "hash" to hash,
            "day" to file.settledOn,
            "payments" to refs.size,
            "gross" to file.payments.sumOf { it.amountCents },
            "fee" to file.payments.sumOf { it.feeCents },
            "settlement" to key.settlementId,
        ).update()
        reconciliation.settled(key.merchantId, refs)
    }

    private fun reject(settlementId: UUID, reason: String) {
        db.sql(
            """
            UPDATE settlements SET state = 'REJECTED', rejection = :reason
            WHERE settlement_id = :settlement AND state = 'WAITING'
            """,
            "reason" to reason,
            "settlement" to settlementId,
        ).update()
    }
}
