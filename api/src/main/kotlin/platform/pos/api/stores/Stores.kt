package platform.pos.api.stores

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.StoreDto
import platform.pos.api.contract.office.StoreRequestDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import java.time.ZoneId

/** The stores of a merchant. */
@Service
class Stores(private val db: JdbcClient, private val transactions: MerchantTransactions, private val audit: AuditLog) {
    fun list(caller: OfficePrincipal): List<StoreDto> = transactions.read(caller.merchantId) {
        db.sql("SELECT store_id, name, address, time_zone, cash_rounding FROM stores ORDER BY name").all()
    }

    fun create(caller: OfficePrincipal, request: StoreRequestDto): StoreDto {
        caller.requireOwner()
        if (request.timeZone !in ZoneId.getAvailableZoneIds()) {
            throw ApiProblem.badRequest("timeZone: ${request.timeZone} is no time zone")
        }
        return transactions.write(caller.merchantId) {
            val sql = """
                INSERT INTO stores (merchant_id, name, address, time_zone, cash_rounding)
                VALUES (:merchant, :name, :address, :zone, :rounding)
                RETURNING store_id, name, address, time_zone, cash_rounding
            """
            val store = orConflict("A store has this name already") {
                db.sql(
                    sql,
                    "merchant" to caller.merchantId,
                    "name" to request.name,
                    "address" to request.address,
                    "zone" to request.timeZone,
                    "rounding" to request.cashRounding.name,
                ).one<StoreDto>()
            }
            audit.add(caller.merchantId, caller.userId, "store-created", store.storeId)
            store
        }
    }

    private fun <T> orConflict(detail: String, work: () -> T): T = try {
        work()
    } catch (_: DuplicateKeyException) {
        throw ApiProblem.conflict("name-in-use", detail)
    }
}
