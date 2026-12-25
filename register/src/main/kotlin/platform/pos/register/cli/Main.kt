package platform.pos.register.cli

import com.github.ajalt.clikt.command.SuspendingCliktCommand
import com.github.ajalt.clikt.command.main
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.obj
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.convert
import com.github.ajalt.clikt.parameters.arguments.default
import com.github.ajalt.clikt.parameters.arguments.help
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.path
import kotlinx.coroutines.withTimeoutOrNull
import platform.pos.register.HttpPosServer
import platform.pos.register.Loyalty
import platform.pos.register.NotPossible
import platform.pos.register.PayWith
import platform.pos.register.Refused
import platform.pos.register.SimulatedTerminal
import platform.pos.register.Sync
import platform.pos.register.Till
import platform.pos.register.Unreachable
import platform.pos.register.accessOf
import platform.pos.register.contract.SoldSaleDto
import platform.pos.register.dollars
import platform.pos.register.enrol
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.seconds

suspend fun main(args: Array<String>) = PosTill().main(args)

/** The till as a program: one command for each thing a cashier does. */
class PosTill : SuspendingCliktCommand("pos-till") {
    private val data: Path by option("--data", envvar = "POS_TILL_DATA", help = "The directory of this till")
        .path(canBeFile = false).default(Path("till"))

    init {
        subcommands(Enrol(), Status(), PriceList(), Open(), Sell(), ShowSale(), Refund(), MoveCash(), Close())
        subcommands(Member(), SyncNow())
    }

    override fun help(context: Context) = """
        A till that also works without a network.

        What it does is written into a journal on this machine first, and handed to the server as soon as it answers.
    """.trimIndent()

    override suspend fun run() {
        currentContext.obj = data
    }
}

private class Enrol : SuspendingCliktCommand("enrol") {
    private val directory by requireObject<Path>()
    private val address by argument().convert { it.trimEnd('/') }.help("Such as https://pos.example.com")
    private val code by argument().convert { it.uppercase() }.help("The one-time code from the back office")

    override fun help(context: Context) = "Make this a till of a store"

    override suspend fun run() {
        val state = HttpPosServer(address).use { server ->
            try {
                enrol(directory, address, code, server)
            } catch (failure: Unreachable) {
                throw CliktError(failure.message)
            } catch (refusal: Refused) {
                throw CliktError(refusal.detail)
            } catch (problem: NotPossible) {
                throw CliktError(problem.message)
            }
        }
        echo("This is ${state.registerName} of ${state.merchantName}, ${state.store.name}.")
    }
}

/** A command of a till that is enrolled. Afterwards it gives the server a moment to take what is new. */
private abstract class TillCommand(name: String, private val help: String) : SuspendingCliktCommand(name) {
    private val directory by requireObject<Path>()

    override fun help(context: Context) = help

    final override suspend fun run() {
        val access = accessOf(directory) ?: throw CliktError("Enrol this till first: pos-till enrol ADDRESS CODE")
        try {
            HttpPosServer(access.address, access.token).use { server ->
                Till.open(directory, server, SimulatedTerminal()).use { till ->
                    if (till.prices.version == 0L) till.sync.round()
                    run(till)
                    val status = withTimeoutOrNull(PATIENCE) { till.sync.round() }
                    report(till, status, server.clockAhead)
                }
            }
        } catch (problem: NotPossible) {
            throw CliktError(problem.message)
        } catch (problem: IOException) {
            throw CliktError(problem.message)
        }
    }

    abstract suspend fun run(till: Till)

    /** @param status null if the server has not answered in time */
    private fun report(till: Till, status: Sync.Status?, clockAhead: Duration?) {
        val problem = when (status) {
            null -> "The server takes too long"
            is Sync.Status.Online -> null
            is Sync.Status.Offline -> status.reason
            is Sync.Status.NeedsHelp -> status.problem
        }
        if (problem != null) echo("Not handed over yet: ${till.sync.waiting()}. $problem", err = true)
        if (clockAhead != null && clockAhead.abs() > MAX_CLOCK_DRIFT) {
            echo(
                "The clock of this till is wrong by ${clockAhead.toMinutes()} minutes. Sales get a wrong time.",
                err = true,
            )
        }
    }

    private companion object {
        /** Nobody wants to wait for a slow network after each sale. The next command goes on with it. */
        val PATIENCE = 5.seconds
        val MAX_CLOCK_DRIFT: Duration = Duration.ofMinutes(2)
    }
}

private class Status : TillCommand("status", "Where this till stands") {
    override suspend fun run(till: Till) {
        val state = till.settings
        echo("${state.registerName} of ${state.merchantName}, ${state.store.name}")
        val shift = till.shift
        echo(shift?.let { "${it.cashier} is working, ${dollars(it.cashCents)} in the drawer" } ?: "No shift is open")
        echo("${till.prices.products.size} products, prices of version ${till.prices.version}")
    }
}

private class PriceList : TillCommand("prices", "What is for sale") {
    private val search by argument().help("Part of the name or of the article number").default("")

    override suspend fun run(till: Till) {
        till.prices.products.values
            .filter { it.name.contains(search, ignoreCase = true) || it.sku.contains(search, ignoreCase = true) }
            .sortedBy { it.sku }
            .forEach { echo("%-16s %10s  %s".format(it.sku, dollars(it.priceCents), it.name)) }
    }
}

private class Open : TillCommand("open", "Start a shift") {
    private val cashier by argument().help("Your name")
    private val float by argument().convert { cents(it) }.help("The money in the drawer, such as 100.00")

    override suspend fun run(till: Till) = till.openShift(cashier, float)
}

private class Sell : TillCommand("sell", "Sell something. Cash if nothing else is said") {
    private val items by argument("item").multiple(required = true)
        .help("Barcode or article number, and how many if it is more than one: MUG=3")
    private val card by option("--card", help = "Pay by card").flag()
    private val cash by option("--cash", metavar = "GIVEN", help = "What the customer gives, to compute the change")
        .convert { cents(it) }
    private val member by option("--member", metavar = "PHONE", help = "A member collects points: +12125550123")
    private val points by option("--points", help = "How many points the member spends. One is worth a cent")
        .long().default(0)

    override suspend fun run(till: Till) {
        val cart = till.newCart()
        for (item in items) cart.add(item.substringBefore('='), quantity(item.substringAfter('=', "1")))
        val loyalty = member?.let { Loyalty(till.member(it).memberId, points) }
        echo(till.sell(cart, if (card) PayWith.Card else PayWith.Cash(cash), loyalty).text)
    }
}

private class ShowSale : TillCommand("sale", "Show a sale, to refund some of it") {
    private val receipt by argument().help("The code at the end of the receipt")

    override suspend fun run(till: Till) = till.findSale(receipt).lines.forEach { line ->
        val refunded = if (line.refundedQuantity > 0) ", ${line.refundedQuantity} refunded" else ""
        echo("Line ${line.lineNo}: ${line.quantity} x ${line.productName}$refunded, ${dollars(line.netCents)} and tax")
    }
}

private class Refund : TillCommand("refund", "Pay back a sale, or some of it") {
    private val receipt by argument().help("The code at the end of the receipt")
    private val lines by argument("line").multiple()
        .help("Number of the line, and how many of it: 2=1. Without any, everything that is left")
    private val card by option("--card", help = "Back to the card. Cash if nothing is said").flag()

    override suspend fun run(till: Till) {
        val quantities = lines
            .associate { quantity(it.substringBefore('=')) to quantity(it.substringAfter('=', "1")) }
            .ifEmpty { till.findSale(receipt).whatIsLeft() }
        echo(till.refund(receipt, quantities, if (card) PayWith.Card else PayWith.Cash()).text)
    }

    private fun SoldSaleDto.whatIsLeft() =
        lines.associate { it.lineNo to it.quantity - it.refundedQuantity }.filterValues { it > 0 }
}

private class MoveCash : TillCommand("cash", "Put money into the drawer, or take some out") {
    private val amount by option("--amount", help = "Such as 50.00, or -200.00 to take it out")
        .convert { cents(it) }.required()
    private val reason by argument().help("Why, such as \"to the bank\"")

    override suspend fun run(till: Till) = till.moveCash(amount, reason)
}

private class Close : TillCommand("close", "Count the drawer and end the shift") {
    private val counted by argument().convert { cents(it) }.help("What you counted, such as 312.40")

    override suspend fun run(till: Till) {
        val difference = till.closeShift(counted)
        echo(if (difference == 0L) "The drawer is right" else "The drawer is off by ${dollars(difference)}")
    }
}

private class Member : TillCommand("member", "Find a loyalty member, or sign one up") {
    private val phone by argument().help("Such as +12125550123")
    private val name by argument().help("Only to sign up").optional()

    override suspend fun run(till: Till) {
        val member = name?.let { till.join(phone, it) } ?: till.member(phone)
        echo("${member.name} has ${member.points} points")
    }
}

private class SyncNow : TillCommand("sync", "Hand over what is waiting, and get the new prices") {
    override suspend fun run(till: Till) = Unit
}

private fun cents(text: String): Long = try {
    BigDecimal(text).movePointRight(2).longValueExact()
} catch (_: ArithmeticException) {
    throw CliktError("$text is no amount in dollars and cents")
} catch (_: NumberFormatException) {
    throw CliktError("$text is no amount in dollars and cents")
}

private fun quantity(text: String): Int = text.toIntOrNull() ?: throw CliktError("$text is no number")
