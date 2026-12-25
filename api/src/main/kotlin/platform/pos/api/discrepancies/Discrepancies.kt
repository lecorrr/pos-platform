package platform.pos.api.discrepancies

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.DiscrepancyDto
import platform.pos.api.contract.office.DiscrepancyKindDto
import platform.pos.api.contract.office.DiscrepancyPageDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.Page
import platform.pos.api.platform.PageCursor
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.api.platform.sqlForAll
import java.util.UUID

/** Something that does not add up. [subject] says what it is about, and one subject is found once. */
data class Finding(
    val kind: DiscrepancyKindDto,
    val subject: String,
    val detail: String,
    val storeId: UUID? = null,
    val registerId: UUID? = null,
    val saleId: UUID? = null,
    val expectedCents: Long? = null,
    val actualCents: Long? = null,
)

/**
 * The list of what a person should look at. Goods and money have changed hands by the time the server hears of it, so
 * it refuses nothing: it writes down what happened, and here what is odd about it.
 */
@Service
class Discrepancies(
    private val db: JdbcClient,
    private val batches: NamedParameterJdbcOperations,
    private val transactions: MerchantTransactions,
    private val audit: AuditLog,
) {
    /**
     * In the transaction of the caller. One that is open already is brought up to date; one that somebody closed stays
     * closed.
     */
    fun report(merchantId: UUID, findings: List<Finding>) {
        batches.sqlForAll(
            """
            INSERT INTO discrepancies
                (merchant_id, kind, subject, detail, store_id, register_id, sale_id, expected_cents, actual_cents)
            VALUES (:merchant, :kind, :subject, :detail, :store, :register, :sale, :expected, :actual)
            ON CONFLICT ON CONSTRAINT discrepancies_are_found_once DO UPDATE
                SET detail = excluded.detail, expected_cents = excluded.expected_cents,
                    actual_cents = excluded.actual_cents
                WHERE discrepancies.closed_at IS NULL
            """,
            findings.map {
                mapOf(
                    "merchant" to merchantId,
                    "kind" to it.kind.name,
                    "subject" to it.subject,
                    "detail" to it.detail,
                    "store" to it.storeId,
                    "register" to it.registerId,
                    "sale" to it.saleId,
                    "expected" to it.expectedCents,
                    "actual" to it.actualCents,
                )
            },
        )
    }

    fun report(merchantId: UUID, finding: Finding) = report(merchantId, listOf(finding))

    /** Closes discrepancies that are none any more, for example because the missing sale arrived. */
    fun resolve(kind: DiscrepancyKindDto, subjects: Collection<String>, note: String) {
        if (subjects.isEmpty()) return
        db.sql(
            """
            UPDATE discrepancies SET closed_at = now(), closing_note = :note
            WHERE kind = :kind AND subject = ANY(:subjects) AND closed_at IS NULL
            """,
            "kind" to kind.name,
            "subjects" to subjects.toTypedArray(),
            "note" to note,
        ).update()
    }

    fun list(caller: OfficePrincipal, onlyOpen: Boolean, after: String?, limit: Int): DiscrepancyPageDto =
        transactions.read(caller.merchantId) {
            val rows = db.sql(
                """
                $DISCREPANCY
                WHERE (NOT :onlyOpen OR closed_at IS NULL)
                  AND (:after::uuid IS NULL OR discrepancy_id < :after::uuid)
                ORDER BY discrepancy_id DESC LIMIT :limit
                """,
                "onlyOpen" to onlyOpen,
                "after" to after?.let { PageCursor.parse(it, parts = 1) { (id) -> UUID.fromString(id) } },
                "limit" to limit + 1,
            ).all<DiscrepancyDto>()
            val page = Page(rows, limit) { PageCursor.of(it.discrepancyId) }
            val open = db.sql("SELECT count(*) FROM discrepancies WHERE closed_at IS NULL").one<Long>()
            DiscrepancyPageDto(page.items, open, page.next)
        }

    fun close(caller: OfficePrincipal, discrepancyId: UUID, note: String): DiscrepancyDto =
        transactions.write(caller.merchantId) {
            val found = find(discrepancyId)
            if (found.closedAt != null) throw ApiProblem.conflict("already-closed", "Somebody has closed it already")
            db.sql(
                """
                UPDATE discrepancies SET closed_at = now(), closed_by = :user, closing_note = :note
                WHERE discrepancy_id = :id
                """,
                "user" to caller.userId,
                "note" to note,
                "id" to discrepancyId,
            ).update()
            audit.add(caller.merchantId, caller.userId, "discrepancy-closed", discrepancyId)
            find(discrepancyId)
        }

    /** In the transaction of the caller. */
    fun find(discrepancyId: UUID): DiscrepancyDto =
        db.sql("$DISCREPANCY WHERE discrepancy_id = :id", "id" to discrepancyId).oneOrNull()
            ?: throw ApiProblem.notFound("discrepancy")

    fun subjectOf(discrepancyId: UUID): String =
        db.sql("SELECT subject FROM discrepancies WHERE discrepancy_id = :id", "id" to discrepancyId).one()

    private companion object {
        const val DISCREPANCY = """
            SELECT discrepancy_id, kind, detail, store_id, register_id, sale_id, expected_cents, actual_cents, found_at,
                   closed_at, users.name AS closed_by, closing_note
            FROM discrepancies LEFT JOIN users
                ON users.merchant_id = discrepancies.merchant_id AND users.user_id = closed_by
        """
    }
}
