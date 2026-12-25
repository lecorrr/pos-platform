package platform.pos.simulator

import com.github.ajalt.clikt.command.SuspendingCliktCommand
import com.github.ajalt.clikt.command.main
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.restrictTo
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

suspend fun main(args: Array<String>) = Simulator().main(args)

private class Simulator : SuspendingCliktCommand("pos-simulator") {
    private val address by option(help = "Such as http://localhost:8080").required()
    private val email by option(help = "Of an owner").required()
    private val password by option(envvar = "POS_PASSWORD", help = "At least 15 characters").required()
    private val invitation by option(help = "Only the first time: the token that create-merchant returned")
    private val stores by option().int().restrictTo(min = 1).default(3)
    private val tills by option(help = "Per store").int().restrictTo(min = 1).default(2)
    private val days by option(help = "Days before today to work through").int().restrictTo(min = 0).default(14)
    private val customers by option(help = "Per till and day").int().restrictTo(min = 0).default(40)
    private val liveSeconds by option(help = "To work in the present after that").int().restrictTo(min = 0).default(0)
    private val pauseMillis by option(help = "Between two customers then").int().restrictTo(min = 0).default(0)
    private val troubles by option(help = "Bad networks, loose cables and power cuts").flag()
    private val mistakes by option(help = "Miscounted drawers and wrong settlement files").flag()
    private val calm by option(help = "Nobody changes a price or pays with points").flag()
    private val seed by option().long().default(1)
    private val name by option(help = "Added to the names of the stores, for a second run").default("")

    override fun help(context: Context) =
        "Lets a chain of stores sell for some time, and then checks that everybody's numbers agree."

    @OptIn(ExperimentalPathApi::class)
    override suspend fun run() {
        val plan = Plan(
            stores = stores,
            tillsPerStore = tills,
            days = days,
            customers = customers,
            liveFor = liveSeconds.seconds,
            pause = pauseMillis.milliseconds,
            troubles = if (troubles) Troubles.MANY else Troubles.NONE,
            mistakes = mistakes,
            isCalm = calm,
            seed = seed,
            runName = name,
        )
        val directory = createTempDirectory("pos-simulator")
        val differences = Office(address).use { office ->
            office.signIn(email, password, invitation)
            Simulation(office, address, directory, plan) { echo(it) }.run()
        }
        if (differences.isEmpty()) {
            directory.deleteRecursively()
            echo("Everything adds up")
        } else {
            differences.forEach { echo(it, err = true) }
            echo("The tills are still in $directory", err = true)
            throw ProgramResult(1)
        }
    }
}
