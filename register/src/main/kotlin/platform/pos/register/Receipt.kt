package platform.pos.register

import platform.pos.register.contract.RefundDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.SaleDto
import platform.pos.register.contract.TenderDto
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.absoluteValue

/**
 * What the customer takes home.
 *
 * @property code finds the sale again, for a refund
 */
class Receipt(val code: String, val text: String, val changeCents: Long)

fun dollars(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    return "$sign$%,d.%02d".format(Locale.US, cents.absoluteValue / 100, cents.absoluteValue % 100)
}

/** Lays out a receipt for a printer that has [width] characters in a line. */
internal class ReceiptPrinter(private val width: Int = 42) {
    /** @param names by the number of the line */
    fun print(shop: RegisterStateDto, at: Instant, sale: SaleDto, names: Map<Int, String>, changeCents: Long): Receipt {
        val text = page(shop, at, sale.receiptToken) {
            for (line in sale.lines) {
                row("${line.quantity} x ${names.getValue(line.lineNo)}", line.netCents)
                val saved = line.promotionCents + line.rewardCents
                if (saved > 0) appendLine("  you save ${dollars(saved)}")
            }
            rule()
            sums(sale.netCents, sale.taxCents, sale.cashRoundingCents, "Total")
            for (tender in sale.tenders) {
                // The sale has what stays in the drawer. The customer looks for what they have handed over.
                row(tender.name(), tender.amountCents + if (tender.card == null) changeCents else 0)
            }
            if (changeCents > 0) row("Change", changeCents)
        }
        return Receipt(sale.receiptToken, text, changeCents)
    }

    fun print(shop: RegisterStateDto, at: Instant, refund: RefundDto, names: Map<Int, String>): Receipt {
        val text = page(shop, at, refund.receiptToken) {
            appendLine("REFUND")
            for (line in refund.lines) row("${line.quantity} x ${names.getValue(line.lineNo)}", line.netCents)
            rule()
            sums(refund.netCents, refund.taxCents, refund.cashRoundingCents, "Paid back")
            for (tender in refund.tenders) row(tender.name(), tender.amountCents)
        }
        return Receipt(refund.receiptToken, text, changeCents = 0)
    }

    private fun page(shop: RegisterStateDto, at: Instant, code: String, content: StringBuilder.() -> Unit) =
        buildString {
            appendLine(shop.merchantName.take(width))
            appendLine("${shop.store.name}, ${shop.store.address}".take(width))
            appendLine(TIME.withZone(ZoneId.of(shop.store.timeZone)).format(at))
            rule()
            content()
            appendLine()
            appendLine("${shop.receiptsAddress}/$code")
            append("Receipt $code")
        }

    private fun TenderDto.name() = card?.let { "${it.brand} ${it.last4}" } ?: "Cash"

    private fun StringBuilder.sums(net: Long, tax: Long, rounding: Long, total: String) {
        row("Subtotal", net)
        row("Sales tax", tax)
        if (rounding != 0L) row("Rounded to a nickel", rounding)
        row(total, net + tax + rounding)
    }

    private fun StringBuilder.row(label: String, cents: Long) {
        val amount = dollars(cents)
        val room = width - amount.length - 1
        appendLine(label.take(room).padEnd(room + 1) + amount)
    }

    private fun StringBuilder.rule() {
        appendLine("-".repeat(width))
    }

    companion object {
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.US)
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

        /** 130 random bits, so nobody can guess the address of somebody else's receipt. */
        fun newCode(random: SecureRandom) = String(CharArray(26) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }
}
