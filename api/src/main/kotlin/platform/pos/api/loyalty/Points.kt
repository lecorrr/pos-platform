package platform.pos.api.loyalty

import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.api.sales.RefundMatched
import platform.pos.api.sales.SaleRecorded
import java.util.UUID

enum class Movement { EARNED, TAKEN_BACK }

/** Moves points. The balance of a member is the sum of the movements, so there is no number that could go stale. */
@Component
class Points(private val db: JdbcClient) {
    @EventListener
    fun on(event: SaleRecorded) {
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

    /** @param causeId the sale or the refund; each moves points of one kind once */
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
