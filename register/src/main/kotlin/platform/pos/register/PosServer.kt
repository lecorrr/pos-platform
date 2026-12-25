package platform.pos.register

import platform.pos.register.contract.EnrolmentDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.JournalReceiptDto
import platform.pos.register.contract.MemberDto
import platform.pos.register.contract.PriceBookChangesDto
import platform.pos.register.contract.RedemptionDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.SoldSaleDto
import java.io.IOException
import java.time.Duration

/** Nobody answered, or not our server. The till goes on without it and tries again later. */
class Unreachable(reason: String, cause: Throwable? = null) : IOException(reason, cause)

/**
 * The server heard us and said no.
 *
 * @property code for programs, see the contract
 */
class Refused(val status: Int, val code: String, val detail: String, val expectedSeq: Long? = null) :
    RuntimeException("$detail ($code)")

/** What a till asks the server. Every call throws [Unreachable] or [Refused] when it does not work. */
interface PosServer {
    suspend fun enrol(code: String): EnrolmentDto

    suspend fun state(): RegisterStateDto

    suspend fun priceBook(since: Long): PriceBookChangesDto

    suspend fun append(entries: List<JournalEntryDto>): JournalReceiptDto

    suspend fun saleByReceipt(receiptToken: String): SoldSaleDto

    suspend fun member(phone: String): MemberDto

    suspend fun join(phone: String, name: String): MemberDto

    suspend fun redeem(redemptionId: String, memberId: String, points: Long): RedemptionDto

    /** How far the clock of the till is ahead of the server's. Null as long as nobody has answered. */
    val clockAhead: Duration?
}
