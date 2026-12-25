package platform.pos.api.platform

import io.awspring.cloud.sqs.operations.SendBatchOperationFailedException
import io.awspring.cloud.sqs.operations.SqsOperations
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.NestedExceptionUtils.getMostSpecificCause
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.messaging.support.GenericMessage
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

    data class Message(val messageId: Long, val topic: String, val body: String)

    /** Sent, but still in the table. It outlives a run that ended because the database was too busy to delete them. */
    private var sent = emptyList<Long>()

    /** Under load every transaction is a wait for a connection. That is why it takes many, and only one for both steps. */
    @Scheduled(fixedDelayString = "\${pos.outbox.interval:PT1S}")
    fun sendAll() {
        do {
            val messages = transaction.execute {
                deleteSent()
                lease()
            }.orEmpty()
            sent = messages.groupBy { it.topic }.flatMap { (topic, ofTopic) ->
                requests(ofTopic).flatMap { send(topic, it) }
            }
        } while (messages.size == BATCH_SIZE)
        deleteSent()
        sent = emptyList()
    }

    /**
     * Takes the next messages by moving them into the future. If this instance dies, they come up again. The
     * transaction ends before anything goes over the network.
     */
    private fun lease(): List<Message> {
        val sql = """
            UPDATE outbox SET attempts = attempts + 1, due_at = now() + make_interval(secs => :lease)
            WHERE message_id IN (
                SELECT message_id FROM outbox WHERE due_at <= now()
                ORDER BY due_at, message_id LIMIT :batch FOR UPDATE SKIP LOCKED
            )
            RETURNING message_id, topic, body
        """
        return db.sql(sql, "lease" to properties.lease.toSeconds(), "batch" to BATCH_SIZE).all<Message>()
    }

    /** SQS refuses a request as a whole if it is too long, so what is too long together goes one after the other. */
    private fun requests(messages: List<Message>): List<List<Message>> = buildList {
        var start = 0
        var bytes = 0
        messages.forEachIndexed { index, message ->
            val length = message.body.toByteArray().size
            val isFull = index - start == MAX_PER_REQUEST || bytes + length > MAX_BYTES_PER_REQUEST
            if (isFull && index > start) {
                add(messages.subList(start, index))
                start = index
                bytes = 0
            }
            bytes += length
        }
        add(messages.subList(start, messages.size))
    }

    /**
     * Returns the ids of those that have arrived. The others stay in the table and come up again when the lease runs
     * out. An alarm watches the age.
     */
    private fun send(topic: String, messages: List<Message>): List<Long> {
        val queue = properties.queues.getValue(topic)
        val envelopes = messages.map { GenericMessage(it.body) }
        val ids = envelopes.map { it.headers.id }.zip(messages.map { it.messageId }).toMap()
        val arrived = try {
            sqs.sendMany(queue, envelopes).successful()
        } catch (failure: SendBatchOperationFailedException) {
            val result = failure.getSendBatchResult(String::class.java)
            result.failed().forEach {
                log.warn("Could not send outbox message {}: {}", ids[it.message().headers.id], it.errorMessage())
            }
            result.successful()
        } catch (failure: RuntimeException) {
            val reason = "${getMostSpecificCause(failure)}"
            log.warn("Could not send outbox messages {} to {}: {}", ids.values, queue, reason)
            emptyList()
        }
        return arrived.map { ids.getValue(it.message().headers.id) }
    }

    private fun deleteSent() {
        if (sent.isNotEmpty()) db.sql("DELETE FROM outbox WHERE message_id IN (:ids)", "ids" to sent).update()
    }

    private fun oldestSeconds(): Double =
        db.sql("SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)::float8 FROM outbox").one()

    private companion object {
        const val BATCH_SIZE = 200

        // The limits of SQS: ten messages and 1,048,576 bytes, a few of which are for the attributes.
        const val MAX_PER_REQUEST = 10
        const val MAX_BYTES_PER_REQUEST = 1_000_000
    }
}
