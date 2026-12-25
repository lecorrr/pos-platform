package platform.pos.api.loyalty

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.access.RegisterPrincipal
import platform.pos.api.contract.register.MemberDto
import platform.pos.api.contract.register.MemberRequestDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.util.UUID

/** Members of the loyalty programme. */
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
