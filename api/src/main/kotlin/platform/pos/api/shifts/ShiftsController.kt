package platform.pos.api.shifts

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.ShiftDto
import platform.pos.api.contract.office.ShiftPageDto
import platform.pos.api.contract.office.ShiftsApi
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.Page
import platform.pos.api.platform.PageCursor
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import java.time.OffsetDateTime
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class ShiftsController(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val principal: CurrentPrincipal,
) : ShiftsApi {
    private data class ShiftKey(val openedAt: OffsetDateTime, val shiftId: UUID)

    override fun listShifts(storeId: UUID?, after: String?, limit: Int): ShiftPageDto =
        transactions.read(principal.office().merchantId) {
            val key = after?.let { cursor ->
                PageCursor.parse(cursor, parts = 2) { (at, id) ->
                    ShiftKey(OffsetDateTime.parse(at), UUID.fromString(id))
                }
            }
            val rows = db.sql(
                """
                SELECT shift_id, store_id, register_id, opened_at, opened_by, float_cents, closed_at, expected_cents,
                       counted_cents
                FROM shifts
                WHERE (:store::uuid IS NULL OR store_id = :store)
                  AND (:openedAt::timestamptz IS NULL OR (opened_at, shift_id) < (:openedAt::timestamptz, :shift::uuid))
                ORDER BY opened_at DESC, shift_id DESC LIMIT :limit
                """,
                "store" to storeId,
                "openedAt" to key?.openedAt,
                "shift" to key?.shiftId,
                "limit" to limit + 1,
            ).all<ShiftDto>()
            val page = Page(rows, limit) { PageCursor.of(it.openedAt, it.shiftId) }
            ShiftPageDto(page.items, page.next)
        }
}
