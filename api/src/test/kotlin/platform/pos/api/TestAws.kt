package platform.pos.api

import org.awaitility.Awaitility.await
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import platform.pos.shared.ReceiptMessage
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Event
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model.DeleteMessageBatchRequestEntry
import software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES
import software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE
import software.amazon.awssdk.services.sqs.model.QueueAttributeName.QUEUE_ARN
import java.net.URI
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** One AWS emulator for all tests of this module. */
object TestAws {
    const val RECEIPTS_QUEUE = "receipts"
    const val SETTLEMENTS_QUEUE = "settlements"
    const val SETTLEMENTS_BUCKET = "settlements"

    private val container =
        GenericContainer("ministackorg/ministack:1.6.4")
            .withEnv("SERVICES", "sqs,s3,sts,iam")
            .withExposedPorts(4566)
            .waitingFor(Wait.forHttp("/_ministack/health"))
            .apply { start() }

    val endpoint: String = "http://${container.host}:${container.getMappedPort(4566)}"

    val sqs: SqsClient = SqsClient.builder().forTests().build()
    val s3: S3Client =
        S3Client
            .builder()
            .forTests()
            .forcePathStyle(true)
            .build()

    init {
        sqs.createQueue { it.queueName(RECEIPTS_QUEUE) }
        sqs.createQueue { it.queueName(SETTLEMENTS_QUEUE) }
        s3.createBucket { it.bucket(SETTLEMENTS_BUCKET) }
        // As in infra/: S3 reports every new object to the queue.
        val queueArn = sqs.getQueueAttributes { it.queueUrl(queueUrl(SETTLEMENTS_QUEUE)).attributeNames(QUEUE_ARN) }
            .attributes().getValue(QUEUE_ARN)
        s3.putBucketNotificationConfiguration { request ->
            request.bucket(SETTLEMENTS_BUCKET).notificationConfiguration { configuration ->
                configuration.queueConfigurations({ it.queueArn(queueArn).events(Event.S3_OBJECT_CREATED) })
            }
        }
    }

    fun queueUrl(name: String): String = sqs.getQueueUrl { it.queueName(name) }.queueUrl()

    fun content(text: String): RequestBody = RequestBody.fromString(text)

    private val receipts = ConcurrentHashMap<String, ReceiptMessage>()

    /** The message for one receipt. Hundreds from other tests can be in front of it. */
    fun receipt(token: String): ReceiptMessage = eventually {
        do {
            val arrived = receive(RECEIPTS_QUEUE).map(ReceiptMessage::fromJson)
            arrived.forEach { receipts[it.receiptToken] = it }
        } while (arrived.isNotEmpty() && receipts[token] == null)
        receipts[token]
    }

    /** Takes up to ten messages that are in a queue right now. */
    fun receive(queue: String): List<String> {
        val url = queueUrl(queue)
        val messages = sqs.receiveMessage { it.queueUrl(url).maxNumberOfMessages(10) }.messages()
        if (messages.isNotEmpty()) {
            val taken = messages.map {
                DeleteMessageBatchRequestEntry.builder().id(it.messageId()).receiptHandle(it.receiptHandle()).build()
            }
            sqs.deleteMessageBatch { it.queueUrl(url).entries(taken) }
        }
        return messages.map { it.body() }
    }

    /** Messages in the queue, taken by a listener or not. */
    fun waiting(queue: String): Int {
        val counts = listOf(APPROXIMATE_NUMBER_OF_MESSAGES, APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)
        return sqs.getQueueAttributes { it.queueUrl(queueUrl(queue)).attributeNames(counts) }
            .attributes().values.sumOf { it.toInt() }
    }

    /** Waits until there is something, for work that happens in the background. */
    fun <T : Any> eventually(look: () -> T?): T {
        var found: T? = null
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50)).until {
            found = look()
            found != null
        }
        return found!!
    }

    private fun <B : AwsClientBuilder<B, *>> B.forTests(): B = endpointOverride(URI.create(endpoint))
        .region(Region.US_EAST_1)
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
}
