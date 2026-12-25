package platform.pos.api.platform

import io.awspring.cloud.sqs.operations.SqsOperations
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import platform.pos.api.ApiTest
import platform.pos.api.TestAws
import platform.pos.schema.Migrator
import platform.pos.schema.TestDatabase
import platform.pos.schema.column
import platform.pos.schema.update
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLTransientConnectionException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/** With a database for each test, because the relay of the running application would take the messages away. */
class OutboxRelayTest(@param:Autowired private val sqs: SqsOperations) : ApiTest() {
    private val database = TestDatabase.createEmptyDatabase("outbox_${UUID.randomUUID().toString().take(8)}")
        .also { Migrator(it).migrate(TestDatabase.APP_PASSWORD) }
    private val meters = SimpleMeterRegistry()

    private fun relay(queue: String, database: DataSource = this.database, sqs: SqsOperations = this.sqs) = OutboxRelay(
        JdbcClient.create(database),
        TransactionTemplate(JdbcTransactionManager(database)),
        sqs,
        OutboxProperties(mapOf("receipt" to queue)),
        meters,
    )

    private fun newQueue() = "outbox-${UUID.randomUUID()}".also { name ->
        TestAws.sqs.createQueue { it.queueName(name) }
    }

    private fun received(queue: String): List<String> =
        generateSequence { TestAws.receive(queue).ifEmpty { null } }.flatten().toList()

    private fun DataSource.add(vararg bodies: String) = connection.use { connection ->
        bodies.forEach { connection.update("INSERT INTO outbox (topic, body) VALUES ('receipt', ?)", it) }
    }

    private fun waiting(): List<String> =
        database.connection.use { it.column("SELECT body || ' tried ' || attempts FROM outbox ORDER BY message_id") }

    @Test
    fun `relays that run at the same time send each message once`() {
        val queue = newQueue()
        val bodies = List(500) { "message $it" }
        database.add(*bodies.toTypedArray())

        Executors.newFixedThreadPool(3).use { threads ->
            List(3) { threads.submit { relay(queue).sendAll() } }.forEach { it.get() }
        }

        assertThat(received(queue)).containsExactlyInAnyOrderElementsOf(bodies)
        assertThat(waiting()).isEmpty()
    }

    /** When everybody is busy, each connection and each request is a wait. With one per message, receipts fall behind. */
    @Test
    fun `many messages need only a few connections and requests`() {
        val queue = newQueue()
        database.add(*Array(400) { "message $it" })
        val connections = AtomicInteger()
        val counted = object : DelegatingDataSource(database) {
            override fun getConnection(): Connection = super.getConnection().also { connections.incrementAndGet() }
        }
        val requests = AtomicInteger()
        val countedSqs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SqsOperations::class.java)) {
                _,
                call,
                it,
            ->
            requests.incrementAndGet()
            call.invoke(sqs, *it)
        } as SqsOperations

        relay(queue, database = counted, sqs = countedSqs).sendAll()

        assertThat(received(queue)).hasSize(400)
        assertThat(waiting()).isEmpty()
        assertThat(connections.get()).isLessThanOrEqualTo(4)
        assertThat(requests.get()).isEqualTo(40)
    }

    /** It would be more work for a database that has too much already. */
    @Test
    fun `what was sent is not sent again because no connection was free afterwards`() {
        val queue = newQueue()
        database.add("one", "two")
        val connections = AtomicInteger()
        val busyAfterwards = object : DelegatingDataSource(database) {
            override fun getConnection(): Connection {
                if (connections.incrementAndGet() == 2) throw SQLTransientConnectionException("no connection is free")
                return super.getConnection()
            }
        }
        val relay = relay(queue, database = busyAfterwards)

        assertThatThrownBy { relay.sendAll() }.hasRootCauseInstanceOf(SQLTransientConnectionException::class.java)
        assertThat(waiting()).containsExactly("one tried 1", "two tried 1")
        database.connection.use { it.update("UPDATE outbox SET due_at = now()") }
        relay.sendAll()

        assertThat(waiting()).isEmpty()
        assertThat(received(queue)).containsExactlyInAnyOrder("one", "two")
    }

    @Test
    fun `a message that the queue refuses does not hold up the others`() {
        val queue = newQueue()
        database.add("too long ".repeat(130_000), "one", "two")

        relay(queue).sendAll()

        assertThat(received(queue)).containsExactlyInAnyOrder("one", "two")
        assertThat(waiting()).singleElement().asString().startsWith("too long").endsWith("tried 1")
    }

    @Test
    fun `receipts that are too long for one request together all arrive`() {
        val queue = newQueue()
        val bodies = List(10) { "$it".repeat(300_000) }
        database.add(*bodies.toTypedArray())

        relay(queue).sendAll()

        assertThat(received(queue).map { it.length to it.first() })
            .containsExactlyInAnyOrderElementsOf(bodies.map { it.length to it.first() })
        assertThat(waiting()).isEmpty()
    }

    /** An hour without the queue must not fill the log, and an error in it would get somebody out of bed. */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a queue that is away is a line in the log and no more`(output: CapturedOutput) {
        val queue = "away-${UUID.randomUUID()}"
        database.add("important")

        relay(queue).sendAll()

        assertThat(output.lines().filter { queue in it }).singleElement().asString()
            .contains("\"level\":\"WARN\"").hasSizeLessThan(1_000)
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
