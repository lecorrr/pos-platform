package platform.pos.api.shifts

import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.office.DiscrepancyKindDto.DRAWER_DIFFERS
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.journal.Till
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.api.sales.MoneyMoved
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.math.abs

/** Compares what should be in a cash drawer with what was counted. */
@Component
class Drawers(private val db: JdbcClient, private val discrepancies: Discrepancies) {
    private data class Drawer(val expectedCents: Long, val countedCents: Long, val toleranceCents: Long)

    /** False if the till has no such open shift. */
    fun close(till: Till, shiftId: UUID, closedAt: OffsetDateTime, countedCents: Long): Boolean {
        val drawer = db.sql(
            """
            UPDATE shifts SET closed_at = :closedAt, counted_cents = :counted, expected_cents = $EXPECTED_CENTS
            WHERE shift_id = :shift AND register_id = :register AND closed_at IS NULL
            RETURNING $DRAWER
            """,
            "closedAt" to closedAt,
            "counted" to countedCents,
            "shift" to shiftId,
            "register" to till.registerId,
        ).oneOrNull<Drawer>() ?: return false
        compare(till, shiftId, drawer)
        return true
    }

    /** A shift that is closed gets another sum when one of its entries comes out of quarantine. */
    fun checkAgain(till: Till, shiftId: UUID) {
        val drawer = db.sql(
            """
            UPDATE shifts SET expected_cents = $EXPECTED_CENTS
            WHERE shift_id = :shift AND closed_at IS NOT NULL
            RETURNING $DRAWER
            """,
            "shift" to shiftId,
        ).oneOrNull<Drawer>() ?: return
        compare(till, shiftId, drawer)
    }

    @EventListener
    fun on(moved: MoneyMoved) = checkAgain(moved.till, moved.shiftId)

    private fun compare(till: Till, shiftId: UUID, drawer: Drawer) {
        val subject = shiftId.toString()
        if (abs(drawer.countedCents - drawer.expectedCents) <= drawer.toleranceCents) {
            discrepancies.resolve(DRAWER_DIFFERS, listOf(subject), "It adds up now")
            return
        }
        val finding = Finding(
            DRAWER_DIFFERS,
            subject = subject,
            detail = "The drawer was counted at the end of a shift",
            storeId = till.storeId,
            registerId = till.registerId,
            expectedCents = drawer.expectedCents,
            actualCents = drawer.countedCents,
        )
        discrepancies.report(till.merchantId, finding)
    }

    private companion object {
        const val EXPECTED_CENTS = """
            float_cents
                + (SELECT coalesce(sum(amount_cents), 0) FROM tenders WHERE shift_id = :shift AND kind = 'CASH')
                + (SELECT coalesce(sum(amount_cents), 0) FROM cash_movements WHERE shift_id = :shift)
        """
        const val DRAWER =
            "expected_cents, counted_cents, (SELECT drawer_tolerance_cents FROM merchants) AS tolerance_cents"
    }
}
