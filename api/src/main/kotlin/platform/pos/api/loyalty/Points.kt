package platform.pos.api.loyalty

import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.office.DiscrepancyKindDto.REWARD_WITHOUT_POINTS
import platform.pos.api.contract.register.RedemptionCancelledDto
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.journal.EntryReader
import platform.pos.api.journal.JournalEntry
import platform.pos.api.journal.JournalHandler
import platform.pos.api.journal.Till
import platform.pos.api.journal.UnusableEntry
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.api.sales.RefundMatched
import platform.pos.api.sales.SaleRecorded
import java.util.UUID

enum class Movement { EARNED, TAKEN_BACK, REDEEMED, RELEASED }

/** Moves points. The balance of a member is the sum of the movements, so there is no number that could go stale. */
@Component
class Points(private val db: JdbcClient, private val discrepancies: Discrepancies) {
    @EventListener
    fun on(event: SaleRecorded) {
        spend(event.till, event.sale)
        earn(event.till.merchantId, event.sale)
    }

    /** Points for every whole dollar. A member the server does not know gets none, and the sale still counts. */
    private fun earn(merchantId: UUID, sale: SaleDto) {
        val memberId = sale.memberId ?: return
        val points = db.sql(
            """
            SELECT :net / 100 * points_per_dollar FROM members JOIN merchants USING (merchant_id)
            WHERE member_id = :member
            """,
            "net" to sale.netCents,
            "member" to memberId,
        ).oneOrNull<Long>() ?: return
        move(merchantId, memberId, Movement.EARNED, sale.saleId, points)
    }

    private fun spend(till: Till, sale: SaleDto) {
        val redemptionId = sale.redemptionId
        if (redemptionId == null && sale.rewardCents == 0L) return

        val held = db.sql(
            """
            UPDATE redemptions SET state = 'SPENT'
            WHERE redemption_id = :redemption AND member_id = :member AND state = 'HELD' RETURNING points
            """,
            "redemption" to redemptionId,
            "member" to sale.memberId,
        ).oneOrNull<Long>() ?: 0
        // A point is worth a cent.
        if (sale.rewardCents > held) {
            val finding = Finding(
                REWARD_WITHOUT_POINTS,
                subject = sale.saleId.toString(),
                detail = "The reward was larger than the points that were set aside for it",
                storeId = till.storeId,
                registerId = till.registerId,
                saleId = sale.saleId,
                expectedCents = held,
                actualCents = sale.rewardCents,
            )
            discrepancies.report(till.merchantId, finding)
        } else if (redemptionId != null && sale.memberId != null) {
            move(till.merchantId, sale.memberId, Movement.RELEASED, redemptionId, held - sale.rewardCents)
        }
    }

    private data class Refunded(
        val memberId: UUID,
        val earned: Long,
        val takenBack: Long,
        val soldCents: Long,
        val refundedCents: Long,
    )

    /**
     * Takes back the share of the points that was earned with what is refunded. It counts all refunds of the sale
     * together, so that refunding it in small pieces does not leave points behind.
     */
    @EventListener
    fun on(event: RefundMatched) {
        val refunded = db.sql(
            """
            SELECT earned.member_id, earned.points AS earned, sales.net_cents AS sold_cents,
                   (SELECT coalesce(-sum(points), 0)::bigint FROM point_movements JOIN refunds
                        ON refunds.merchant_id = point_movements.merchant_id AND refund_id = cause_id
                    WHERE kind = 'TAKEN_BACK' AND sale_id = :sale) AS taken_back,
                   (SELECT sum(net_cents)::bigint FROM refunds WHERE sale_id = :sale) AS refunded_cents
            FROM sales JOIN point_movements earned
                ON earned.merchant_id = sales.merchant_id AND earned.kind = 'EARNED' AND earned.cause_id = sale_id
            WHERE sale_id = :sale AND sales.net_cents > 0
            """,
            "sale" to event.saleId,
        ).oneOrNull<Refunded>() ?: return
        val refundedCents = minOf(refunded.refundedCents, refunded.soldCents)
        val toTakeBack = refunded.earned * refundedCents / refunded.soldCents - refunded.takenBack
        move(event.merchantId, refunded.memberId, Movement.TAKEN_BACK, event.refundId, -toTakeBack)
    }

    /** @param causeId the sale, the refund or the redemption; each moves points of one kind once */
    fun move(merchantId: UUID, memberId: UUID, kind: Movement, causeId: UUID, points: Long) {
        if (points == 0L) return
        db.sql(
            """
            INSERT INTO point_movements (merchant_id, member_id, kind, cause_id, points)
            VALUES (:merchant, :member, :kind, :cause, :points)
            """,
            "merchant" to merchantId,
            "member" to memberId,
            "kind" to kind.name,
            "cause" to causeId,
            "points" to points,
        ).update()
    }

    fun balance(memberId: UUID): Long = db.sql(
        "SELECT coalesce(sum(points), 0)::bigint FROM point_movements WHERE member_id = :member",
        "member" to memberId,
    ).one()
}

/** Gives back points that were set aside for a sale that did not happen. */
@Component
class RedemptionCancelledHandler(
    private val reader: EntryReader,
    private val db: JdbcClient,
    private val points: Points,
) : JournalHandler {
    override val kind = "REDEMPTION_CANCELLED"

    private data class Cancelled(val memberId: UUID, val points: Long)

    override fun apply(entry: JournalEntry) {
        val cancelled = reader.read<RedemptionCancelledDto>(entry)
        val redemption = arrayOf<Pair<String, Any?>>("redemption" to cancelled.redemptionId)
        // If the till's request never got here, this row makes sure that it comes too late.
        val unknown = db.sql(
            """
            INSERT INTO redemptions (merchant_id, redemption_id, member_id, register_id, points, state)
            VALUES (:merchant, :redemption, :member, :register, :points, 'CANCELLED')
            ON CONFLICT (merchant_id, redemption_id) DO NOTHING
            """,
            *redemption,
            "merchant" to entry.till.merchantId,
            "member" to cancelled.memberId,
            "register" to entry.till.registerId,
            "points" to cancelled.points,
        ).update() == 1
        if (unknown) return

        val held = db.sql(
            """
            UPDATE redemptions SET state = 'CANCELLED' WHERE redemption_id = :redemption AND state = 'HELD'
            RETURNING member_id, points
            """,
            *redemption,
        ).oneOrNull<Cancelled>()
        if (held != null) {
            points.move(entry.till.merchantId, held.memberId, Movement.RELEASED, cancelled.redemptionId, held.points)
            return
        }
        val state = db.sql("SELECT state FROM redemptions WHERE redemption_id = :redemption", *redemption).one<String>()
        if (state == "SPENT") throw UnusableEntry("The points were spent on a sale already")
    }
}
