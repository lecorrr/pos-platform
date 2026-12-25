package platform.pos.api

import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import platform.pos.schema.NewMerchant
import platform.pos.schema.TestDatabase
import platform.pos.simulator.Office
import platform.pos.simulator.Plan
import platform.pos.simulator.Simulation
import platform.pos.simulator.Troubles
import java.nio.file.Path
import java.util.UUID

/** Real tills against the real API: a week with bad networks, power cuts and human mistakes. */
class SimulationTest : ApiTest() {
    @Test
    fun `whatever happens, the numbers of the tills, the server and the bank agree`(@TempDir directory: Path) {
        val email = "${UUID.randomUUID()}@example.com"
        val merchant = NewMerchant(TestDatabase.owner).create("Simulated Goods", "Olga Owner", email)
        val plan =
            Plan(stores = 2, tillsPerStore = 2, days = 7, customers = 12, troubles = Troubles.MANY, mistakes = true)
        // As "make demo" does when somebody starts it again.
        val again = plan.copy(stores = 1, seed = 2, runName = "13:38:05")

        val differences = Office(address).use { office ->
            runBlocking {
                office.signIn(email, Shop.PASSWORD, merchant.invitationToken)
                listOf(plan, again).flatMap {
                    Simulation(office, address, directory.resolve("run ${it.runName}"), it, ::println).run()
                }
            }
        }

        assertThat(differences).isEmpty()
    }
}
