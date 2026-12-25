package platform.pos.api.settlements

import platform.pos.api.platform.storable
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * What the card processor paid out on one day, one card payment per line and refunds below zero. It is a CSV file with
 * the columns `processor_ref,settled_on,amount,fee` and amounts such as `12.34`.
 */
class SettlementFile(val settledOn: LocalDate, val payments: List<Payment>) {
    class Payment(val processorRef: String, val amountCents: Long, val feeCents: Long)

    class Unreadable(problem: String) : RuntimeException(problem)

    companion object {
        private const val HEADER = "processor_ref,settled_on,amount,fee"
        private val PROCESSOR_REF = Regex("[A-Za-z0-9_-]{6,60}")
        private val AMOUNT = Regex("-?[0-9]{1,9}\\.[0-9]{2}")

        /** Reads all of it or nothing: a file that is half understood would report half of the payments missing. */
        fun parse(text: String): SettlementFile {
            val lines = text.removePrefix("\uFEFF").lines().dropLastWhile(String::isBlank)
            if (lines.firstOrNull() != HEADER) throw Unreadable("The first line has to be $HEADER")

            val days = mutableSetOf<LocalDate>()
            val refs = mutableSetOf<String>()
            val payments = lines.drop(1).mapIndexed { index, line ->
                val lineNo = index + 2
                val fields = line.split(',')
                if (fields.size != 4) throw Unreadable("Line $lineNo has ${fields.size} fields instead of 4")
                val (ref, day, amount, fee) = fields
                if (!PROCESSOR_REF.matches(ref)) throw Unreadable("Line $lineNo: ${quote(ref)} is no payment reference")
                if (!refs.add(ref)) throw Unreadable("Line $lineNo: $ref is in the file twice")
                days += parseDay(day, lineNo)
                Payment(ref, parseCents(amount, lineNo), parseCents(fee, lineNo))
            }
            return when (days.size) {
                0 -> throw Unreadable("There are no payments in the file")
                1 -> SettlementFile(days.single(), payments)
                else -> throw Unreadable("The file is about more than one day: ${days.sorted().take(3).joinToString()}")
            }
        }

        /** How it begins. Whatever was uploaded may be long, and may not even be text. */
        private fun quote(field: String) = "'${field.take(40).storable()}'"

        private fun parseDay(day: String, lineNo: Int): LocalDate = try {
            LocalDate.parse(day)
        } catch (_: DateTimeParseException) {
            throw Unreadable("Line $lineNo: ${quote(day)} is no day such as 2026-12-31")
        }

        private fun parseCents(amount: String, lineNo: Int): Long {
            if (!AMOUNT.matches(amount)) throw Unreadable("Line $lineNo: ${quote(amount)} is no amount such as 12.34")
            return amount.replace(".", "").toLong()
        }
    }
}
