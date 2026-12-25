package platform.pos.api.settlements

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.SettlementDto
import platform.pos.api.contract.office.SettlementPageDto
import platform.pos.api.contract.office.SettlementUploadDto
import platform.pos.api.contract.office.SettlementUploadRequestDto
import platform.pos.api.contract.office.SettlementsApi
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.Page
import platform.pos.api.platform.PageCursor
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.time.Duration
import java.util.UUID

/** @param queue where S3 reports new files */
@ConfigurationProperties("pos.settlements")
data class SettlementProperties(val bucket: String, val queue: String)

/** Where a file lies in the bucket. The import learns from the key alone whose file it is. */
data class SettlementKey(val merchantId: UUID, val settlementId: UUID) {
    override fun toString() = "settlements/$merchantId/$settlementId.csv"

    companion object {
        private const val ID = "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"
        private val PATTERN = Regex("settlements/$ID/$ID\\.csv")

        fun parseOrNull(key: String): SettlementKey? {
            val (merchantId, settlementId) = PATTERN.matchEntire(key)?.destructured ?: return null
            return SettlementKey(UUID.fromString(merchantId), UUID.fromString(settlementId))
        }
    }
}

/** The settlement files of a merchant. */
@Service
class Settlements(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val presigner: S3Presigner,
    private val properties: SettlementProperties,
    private val audit: AuditLog,
) {
    /**
     * The browser sends the file straight to the bucket. The address works for five minutes, for one file of exactly
     * this size and under this name, and the server chose the name.
     */
    fun startUpload(caller: OfficePrincipal, request: SettlementUploadRequestDto): SettlementUploadDto {
        val settlementId = transactions.write(caller.merchantId) {
            val id = db.sql(
                """
                INSERT INTO settlements (merchant_id, file_name, uploaded_by) VALUES (:merchant, :file, :user)
                RETURNING settlement_id
                """,
                "merchant" to caller.merchantId,
                "file" to request.fileName,
                "user" to caller.userId,
            ).one<UUID>()
            audit.add(caller.merchantId, caller.userId, "settlement-uploaded", id)
            id
        }
        val upload = presigner.presignPutObject { presign ->
            presign.signatureDuration(Duration.ofMinutes(5)).putObjectRequest {
                it.bucket(properties.bucket)
                    .key(SettlementKey(caller.merchantId, settlementId).toString())
                    .contentLength(request.sizeBytes)
                    .contentType("text/csv")
            }
        }
        // A browser sets these two itself and does not let a page do it.
        val headers = upload.signedHeaders().filterKeys { it.lowercase() !in setOf("host", "content-length") }
        val method = upload.httpRequest().method().name
        return SettlementUploadDto(settlementId, method, "${upload.url()}", headers.mapValues { it.value.first() })
    }

    fun list(caller: OfficePrincipal, after: String?, limit: Int): SettlementPageDto =
        transactions.read(caller.merchantId) {
            val rows = db.sql(
                """
                SELECT settlement_id, file_name, state, uploaded_at, rejection, settled_on, payments, gross_cents,
                       fee_cents
                FROM settlements WHERE :after::uuid IS NULL OR settlement_id < :after::uuid
                ORDER BY settlement_id DESC LIMIT :limit
                """,
                "after" to after?.let { PageCursor.parse(it, parts = 1) { (id) -> UUID.fromString(id) } },
                "limit" to limit + 1,
            ).all<SettlementDto>()
            val page = Page(rows, limit) { PageCursor.of(it.settlementId) }
            SettlementPageDto(page.items, page.next)
        }
}

@RestController
@RequestMapping(OFFICE_API)
class SettlementsController(private val settlements: Settlements, private val principal: CurrentPrincipal) :
    SettlementsApi {
    override fun listSettlements(after: String?, limit: Int): SettlementPageDto =
        settlements.list(principal.office(), after, limit)

    override fun startSettlementUpload(settlementUploadRequestDto: SettlementUploadRequestDto): SettlementUploadDto =
        settlements.startUpload(principal.office(), settlementUploadRequestDto)
}
