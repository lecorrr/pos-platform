package platform.pos.api.platform

import io.awspring.cloud.sqs.operations.SqsOperations
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import platform.pos.api.ApiTest
import platform.pos.api.TestAws
import platform.pos.schema.Migrator
import platform.pos.schema.TestDatabase
import platform.pos.schema.column
import platform.pos.schema.update
import java.util.UUID
import java.util.concurrent.Executors
import javax.sql.DataSource

/** With a database for each test, because the relay of the running application would take the messages away. */
class OutboxRelayTest(@param:Autowired private val sqs: SqsOperations) : ApiTest() {
    private val database = TestDatabase.createEmptyDatabase("outbox_${UUID.randomUUID().toString().take(8)}")
        .also { Migrator(it).migrate(TestDatabase.APP_PASSWORD) }
    private val meters = SimpleMeterRegistry()

    private fun relay(queue: String) = OutboxRelay(
        JdbcClient.create(database),
        TransactionTemplate(JdbcTransactionManager(database)),
        sqs,
        OutboxProperties(mapOf("receipt" to queue)),
        meters,
    )

    private fun newQueue() = "outbox-${UUID.randomUUID()}".also { name ->
        TestAws.sqs.createQueue { it.queueName(name) }
    }

    private fun DataSource.add(vararg bodies: String) = connection.use { connection ->
        bodies.forEach { connection.update("INSERT INTO outbox (topic, body) VALUES ('receipt', ?)", it) }
    }

    private fun waiting(): List<String> =
        database.connection.use { it.column("SELECT body || ' tried ' || attempts FROM outbox ORDER BY message_id") }

    @Test
    fun `relays that run at the same time send each message once`() {
        val queue = newQueue()
        val bodies = List(170) { "message $it" }
        database.add(*bodies.toTypedArray())

        Executors.newFixedThreadPool(3).use { threads ->
            List(3) { threads.submit { relay(queue).sendAll() } }.forEach { it.get() }
        }

        val received = generateSequence { TestAws.receive(queue).ifEmpty { null } }.flatten().toList()
        assertThat(received).containsExactlyInAnyOrderElementsOf(bodies)
        assertThat(waiting()).isEmpty()
    }

    @Test
    fun `a message that cannot be sent is kept and tried again later`() {
        database.add("important")
        val broken = relay("no-such-queue")

        broken.sendAll()
        broken.sendAll()

        assertThat(waiting()).describedAs("not again at once").containsExactly("important tried 1")
        assertThat(meters.get("pos.outbox.oldest.seconds").gauge().value()).describedAs("for the alarm").isPositive()

        val queue = newQueue()
        database.connection.use { it.update("UPDATE outbox SET due_at = due_at - interval '30 seconds'") }
        relay(queue).sendAll()

        assertThat(waiting()).describedAs("half a minute later").isEmpty()
        assertThat(TestAws.receive(queue)).containsExactly("important")
    }
}
