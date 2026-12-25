package platform.pos.api.platform

import io.awspring.cloud.sqs.operations.SqsOperations
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration

/** Messages for other parts of the system. */
@Component
class Outbox(private val db: JdbcClient) {
    /**
     * Saves a message in the running transaction. It is sent once that commits, and never if it does not. It may be
     * sent twice, so whoever reads it has to cope with that.
     */
    fun add(topic: String, body: String) {
        db.sql("INSERT INTO outbox (topic, body) VALUES (:topic, :body)", "topic" to topic, "body" to body).update()
    }
}

/** @param queues the queue of each topic, by name or URL */
@ConfigurationProperties("pos.outbox")
data class OutboxProperties(val queues: Map<String, String>, val lease: Duration = Duration.ofSeconds(30))

/** Sends what is in the outbox. Every instance runs one, and they do not get in each other's way. */
@Component
class OutboxRelay(
    private val db: JdbcClient,
    private val transaction: TransactionTemplate,
    private val sqs: SqsOperations,
    private val properties: OutboxProperties,
    meters: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    init {
        Gauge.builder("pos.outbox.oldest.seconds", this) { it.oldestSeconds() }
            .description("Age of the oldest message that was not sent yet")
            .register(meters)
    }

    data class Message(val messageId: Long, val topic: String, val body: String, val attempts: Int)

    @Scheduled(fixedDelayString = "\${pos.outbox.interval:PT1S}")
    fun sendAll() {
        do {
            val messages = lease()
            messages.forEach(::send)
        } while (messages.size == BATCH_SIZE)
    }

    /**
     * Takes the next messages by moving them into the future. If this instance dies, they come up again. The
     * transaction ends before anything goes over the network.
     */
    private fun lease(): List<Message> = transaction.execute {
        val sql = """
            UPDATE outbox SET attempts = attempts + 1, due_at = now() + make_interval(secs => :lease)
            WHERE message_id IN (
                SELECT message_id FROM outbox WHERE due_at <= now()
                ORDER BY due_at, message_id LIMIT :batch FOR UPDATE SKIP LOCKED
            )
            RETURNING message_id, topic, body, attempts
        """
        db.sql(sql, "lease" to properties.lease.toSeconds(), "batch" to BATCH_SIZE).all<Message>()
    }.orEmpty()

    private fun send(message: Message) {
        try {
            sqs.send<String> { it.queue(properties.queues.getValue(message.topic)).payload(message.body) }
        } catch (failure: RuntimeException) {
            // It stays in the table and comes up again when the lease runs out. An alarm watches the age.
            log.warn("Could not send outbox message {} (attempt {})", message.messageId, message.attempts, failure)
            return
        }
        db.sql("DELETE FROM outbox WHERE message_id = :id", "id" to message.messageId).update()
    }

    private fun oldestSeconds(): Double =
        db.sql("SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)::float8 FROM outbox").one()

    private companion object {
        const val BATCH_SIZE = 50
    }
}
