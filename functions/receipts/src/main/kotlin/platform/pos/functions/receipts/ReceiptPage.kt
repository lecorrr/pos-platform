package platform.pos.functions.receipts

import kotlinx.html.FlowContent
import kotlinx.html.TBODY
import kotlinx.html.body
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.html
import kotlinx.html.lang
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.style
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.title
import kotlinx.html.tr
import kotlinx.html.unsafe
import platform.pos.shared.ReceiptMessage
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.absoluteValue

/**
 * The page behind the link on a printed receipt. It has no script and loads nothing. The builder escapes every text, so
 * a product called `<script>` is just an odd product.
 */
fun ReceiptMessage.toPage(): String = "<!DOCTYPE html>\n" + createHTML(prettyPrint = false).html {
    val isRefund = kind == ReceiptMessage.Kind.REFUND
    lang = "en"
    head {
        meta(charset = "utf-8")
        meta(name = "viewport", content = "width=device-width")
        meta(name = "robots", content = "noindex")
        title("${if (isRefund) "Refund" else "Receipt"} from $merchantName")
        style { unsafe { raw(CSS) } }
    }
    body {
        main {
            h1 { +merchantName }
            p { +"$storeName, $storeAddress" }
            p { +"${time()} at $registerName" }
            table {
                tbody {
                    lines.forEach { line(it) }
                    amount("Subtotal", netCents, "total")
                    taxes.forEach { amount("Sales tax ${percent(it.rateMillionths)}", it.taxCents) }
                    if (cashRoundingCents != 0L) amount("Rounded for cash", cashRoundingCents)
                    amount(if (isRefund) "Refunded" else "Total", netCents + taxCents + cashRoundingCents, "total")
                    tenders.forEach { amount(it.label, it.amountCents) }
                }
            }
            thanks(isRefund)
        }
    }
}

private fun ReceiptMessage.time(): String = Instant.parse(occurredAt).atZone(ZoneId.of(timeZone)).format(TIME)

private fun TBODY.line(line: ReceiptMessage.Line) = tr {
    th {
        +line.name
        val unitPrice = line.unitPriceCents
        if (line.quantity > 1 || unitPrice == null) {
            span { +if (unitPrice == null) "${line.quantity} returned" else "${line.quantity} × ${dollars(unitPrice)}" }
        }
        if (line.savedCents > 0) span { +"You saved ${dollars(line.savedCents)}" }
    }
    td { +dollars(line.netCents) }
}

private fun TBODY.amount(label: String, cents: Long, classes: String? = null) = tr(classes) {
    th { +label }
    td { +dollars(cents) }
}

private fun FlowContent.thanks(isRefund: Boolean) = p {
    +if (isRefund) "Cards are credited within a few business days." else "Thank you! Bring this receipt for a refund."
}

internal fun dollars(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    return "$sign$%,d.%02d".format(Locale.US, cents.absoluteValue / 100, cents.absoluteValue % 100)
}

internal fun percent(rateMillionths: Int): String =
    BigDecimal.valueOf(rateMillionths.toLong(), 4).stripTrailingZeros().toPlainString() + "%"

private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM d, yyyy, h:mm a", Locale.US)

private val CSS = """
    :root { color-scheme: light dark }
    body { margin: 0; font: 16px/1.5 system-ui, sans-serif }
    main { max-width: 26rem; margin: 0 auto; padding: 2rem 1rem }
    h1 { margin: 0; font-size: 1.5rem }
    p { margin: .25rem 0 }
    table { width: 100%; margin: 1.5rem 0; border-collapse: collapse }
    th, td { padding: .375rem 0; vertical-align: top; text-align: left; font-weight: normal }
    td { text-align: right; font-variant-numeric: tabular-nums }
    th span { display: block; font-size: .875rem; opacity: .75 }
    .total th, .total td { border-top: 1px solid; font-weight: 600 }
""".trimIndent()
