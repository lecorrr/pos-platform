package platform.pos.api.stores

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.access.RegisterPrincipal
import platform.pos.api.access.RegisterTokens
import platform.pos.api.contract.office.EnrolmentCodeDto
import platform.pos.api.contract.office.RegisterInfoDto
import platform.pos.api.contract.office.RegisterRequestDto
import platform.pos.api.contract.office.StoreDto
import platform.pos.api.contract.office.StoreRequestDto
import platform.pos.api.contract.register.CashRoundingDto
import platform.pos.api.contract.register.EnrolmentDto
import platform.pos.api.contract.register.RegisterStateDto
import platform.pos.api.contract.register.RegisterStoreDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.ReceiptPages
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.time.ZoneId
import java.util.UUID

/** Stores and the tills in them. */
@Service
class Stores(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val tokens: RegisterTokens,
    private val receipts: ReceiptPages,
    private val audit: AuditLog,
) {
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

    fun listRegisters(caller: OfficePrincipal): List<RegisterInfoDto> =
        transactions.read(caller.merchantId) { db.sql("$REGISTER ORDER BY registers.name, register_id").all() }

    fun createRegister(caller: OfficePrincipal, request: RegisterRequestDto): EnrolmentCodeDto =
        transactions.write(caller.merchantId) {
            db.sql("SELECT store_id FROM stores WHERE store_id = :store", "store" to request.storeId).oneOrNull<UUID>()
                ?: throw ApiProblem.notFound("store")
            val sql = """
                INSERT INTO registers (merchant_id, store_id, name) VALUES (:merchant, :store, :name)
                RETURNING register_id
            """
            val registerId = orConflict("A register of this store has this name already") {
                db.sql(sql, "merchant" to caller.merchantId, "store" to request.storeId, "name" to request.name)
                    .one<UUID>()
            }
            issueCode(caller, registerId)
        }

    fun issueEnrolmentCode(caller: OfficePrincipal, registerId: UUID): EnrolmentCodeDto =
        transactions.write(caller.merchantId) { issueCode(caller, registerId) }

    private fun issueCode(caller: OfficePrincipal, registerId: UUID): EnrolmentCodeDto {
        val register = register(registerId)
        val (code, expiresAt) = tokens.issueCode(caller.merchantId, registerId)
        audit.add(caller.merchantId, caller.userId, "enrolment-code-issued", registerId)
        return EnrolmentCodeDto(register, code, expiresAt)
    }

    fun revokeRegister(caller: OfficePrincipal, registerId: UUID) = transactions.write(caller.merchantId) {
        register(registerId)
        tokens.revoke(caller.merchantId, registerId)
        audit.add(caller.merchantId, caller.userId, "register-locked-out", registerId)
    }

    private fun register(registerId: UUID): RegisterInfoDto =
        db.sql("$REGISTER WHERE register_id = :register", "register" to registerId).oneOrNull()
            ?: throw ApiProblem.notFound("register")

    fun enrol(code: String): EnrolmentDto {
        val till = tokens.findByCode(code) ?: throw ApiProblem.notFound("enrolment code")
        return transactions.write(till.merchantId) {
            // Together with the token. A code that brought the till none has to be good for another try.
            if (!tokens.useCode(code)) throw ApiProblem.notFound("enrolment code")
            val token = tokens.issue(till)
            audit.add(till.merchantId, null, "register-enrolled", till.registerId)
            EnrolmentDto(token, readState(till))
        }
    }

    /** Every till asks this twice a minute. The office sees from it which tills are online. */
    fun state(caller: RegisterPrincipal): RegisterStateDto = transactions.write(caller.merchantId) {
        // Not a write at every request.
        db.sql(
            """
            UPDATE registers SET last_seen_at = now()
            WHERE register_id = :register AND (last_seen_at IS NULL OR last_seen_at < now() - interval '5 minutes')
            """,
            "register" to caller.registerId,
        ).update()
        readState(caller)
    }

    private fun readState(till: RegisterPrincipal): RegisterStateDto {
        val sql = """
            SELECT merchants.name AS merchant_name, registers.name AS register_name, last_seq, price_book_version,
                   points_per_dollar, store_id, stores.name AS store_name, address, time_zone, cash_rounding
            FROM registers JOIN stores USING (merchant_id, store_id) JOIN merchants USING (merchant_id)
            WHERE register_id = :register
        """
        val row = db.sql(sql, "register" to till.registerId).one<StateRow>()
        return RegisterStateDto(
            merchantId = till.merchantId,
            merchantName = row.merchantName,
            registerId = till.registerId,
            registerName = row.registerName,
            lastSeq = row.lastSeq,
            priceBookVersion = row.priceBookVersion,
            pointsPerDollar = row.pointsPerDollar,
            store = RegisterStoreDto(row.storeId, row.storeName, row.address, row.timeZone, row.cashRounding),
            receiptsAddress = receipts.of(till.merchantId),
        )
    }

    private data class StateRow(
        val merchantName: String,
        val registerName: String,
        val lastSeq: Long,
        val priceBookVersion: Long,
        val pointsPerDollar: Int,
        val storeId: UUID,
        val storeName: String,
        val address: String,
        val timeZone: String,
        val cashRounding: CashRoundingDto,
    )

    private fun <T> orConflict(detail: String, work: () -> T): T = try {
        work()
    } catch (_: DuplicateKeyException) {
        throw ApiProblem.conflict("name-in-use", detail)
    }

    private companion object {
        const val REGISTER = """
            SELECT register_id, store_id, name, token_hash IS NOT NULL AS enrolled, last_seq, last_seen_at
            FROM registers LEFT JOIN register_tokens USING (merchant_id, register_id)
        """
    }
}
