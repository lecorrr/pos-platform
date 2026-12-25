package platform.pos.api.loyalty

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.access.RegisterPrincipal
import platform.pos.api.contract.register.MemberDto
import platform.pos.api.contract.register.MemberRequestDto
import platform.pos.api.contract.register.RedemptionDto
import platform.pos.api.contract.register.RedemptionRequestDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.util.UUID

/** Members of the loyalty programme, and setting points aside for a sale. */
@Service
class Members(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val points: Points,
    private val audit: AuditLog,
) {
    private data class Found(val memberId: UUID, val name: String)

    fun find(merchantId: UUID, phone: String): MemberDto = transactions.read(merchantId) {
        val member = db.sql("SELECT member_id, name FROM members WHERE phone = :phone", "phone" to phone)
            .oneOrNull<Found>() ?: throw ApiProblem.notFound("member")
        MemberDto(member.memberId, member.name, points.balance(member.memberId))
    }

    fun join(caller: RegisterPrincipal, request: MemberRequestDto): MemberDto = try {
        transactions.write(caller.merchantId) {
            val memberId = db.sql(
                "INSERT INTO members (merchant_id, phone, name) VALUES (:merchant, :phone, :name) RETURNING member_id",
                "merchant" to caller.merchantId,
                "phone" to request.phone,
                "name" to request.name,
            ).one<UUID>()
            MemberDto(memberId, request.name, points = 0)
        }
    } catch (_: DuplicateKeyException) {
        throw ApiProblem.conflict("phone-in-use", "This number is a member already")
    }

    private data class Redemption(val memberId: UUID, val registerId: UUID, val points: Long, val state: String)

    fun redeem(caller: RegisterPrincipal, redemptionId: UUID, request: RedemptionRequestDto): RedemptionDto =
        transactions.write(caller.merchantId) {
            // One redemption of a member at a time. Earning points goes on meanwhile: it only refers to the member,
            // and this lock lets that pass.
            db.sql(
                "SELECT member_id FROM members WHERE member_id = :member FOR NO KEY UPDATE",
                "member" to request.memberId,
            ).oneOrNull<UUID>() ?: throw ApiProblem.notFound("member")

            val earlier = db.sql(
                "SELECT member_id, register_id, points, state FROM redemptions WHERE redemption_id = :redemption",
                "redemption" to redemptionId,
            ).oneOrNull<Redemption>()
            if (earlier == null) {
                hold(caller, redemptionId, request)
            } else if (earlier != Redemption(request.memberId, caller.registerId, request.points, "HELD")) {
                throw ApiProblem.conflict("redemption-differs", "This redemption is over, or it was a different one")
            }
            RedemptionDto(redemptionId, request.points, points.balance(request.memberId))
        }

    private fun hold(caller: RegisterPrincipal, redemptionId: UUID, request: RedemptionRequestDto) {
        if (points.balance(request.memberId) < request.points) {
            throw ApiProblem.conflict("not-enough-points", "The member does not have ${request.points} points")
        }
        db.sql(
            """
            INSERT INTO redemptions (merchant_id, redemption_id, member_id, register_id, points, state)
            VALUES (:merchant, :redemption, :member, :register, :points, 'HELD')
            """,
            "merchant" to caller.merchantId,
            "redemption" to redemptionId,
            "member" to request.memberId,
            "register" to caller.registerId,
            "points" to request.points,
        ).update()
        points.move(caller.merchantId, request.memberId, Movement.REDEEMED, redemptionId, -request.points)
    }

    /** Removes what names the person. Sales and points stay, as numbers of nobody. */
    fun forget(caller: OfficePrincipal, memberId: UUID) {
        caller.requireOwner()
        transactions.write(caller.merchantId) {
            val forgotten = db.sql(
                "UPDATE members SET phone = NULL, name = 'Forgotten' WHERE member_id = :member",
                "member" to memberId,
            ).update()
            if (forgotten == 0) throw ApiProblem.notFound("member")
            audit.add(caller.merchantId, caller.userId, "member-forgotten", memberId)
        }
    }
}
