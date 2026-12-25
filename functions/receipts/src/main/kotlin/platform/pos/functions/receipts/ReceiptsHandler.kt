package platform.pos.functions.receipts

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure
import com.amazonaws.services.lambda.runtime.events.SQSEvent
import com.amazonaws.services.lambda.runtime.logging.LogLevel
import platform.pos.shared.ReceiptMessage
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.services.s3.S3Client

/** Where the pages go. */
fun interface Pages {
    fun put(key: String, html: String)
}

/**
 * Makes a page of every message in the queue. The same message twice makes the same page twice, so repeats do no harm.
 *
 * SnapStart takes its picture after the constructor, and a restored function has the client ready.
 */
class ReceiptsHandler(private val pages: Pages) : RequestHandler<SQSEvent, SQSBatchResponse> {
    /** For Lambda. */
    @Suppress("unused")
    constructor() : this(PagesInS3(System.getenv("RECEIPTS_BUCKET") ?: error("RECEIPTS_BUCKET is not set")))

    /** Only the messages that failed come back. After five attempts the queue puts them aside and an alarm rings. */
    override fun handleRequest(event: SQSEvent, context: Context): SQSBatchResponse {
        val failed = event.records.filterNot { record ->
            try {
                val receipt = ReceiptMessage.fromJson(record.body)
                pages.put("receipts/${receipt.merchantId}/${receipt.receiptToken}", receipt.toPage())
                true
            } catch (failure: RuntimeException) {
                // Without the message itself: it says who bought what.
                context.logger.log("No page for message ${record.messageId}: $failure", LogLevel.ERROR)
                false
            }
        }
        return SQSBatchResponse(failed.map { BatchItemFailure(it.messageId) })
    }
}

private class PagesInS3(private val bucket: String) : Pages {
    private val s3 = S3Client.builder()
        .httpClient(UrlConnectionHttpClient.create())
        // The emulator has no DNS name for each bucket.
        .forcePathStyle(System.getenv("S3_PATH_STYLE").toBoolean())
        .build()

    override fun put(key: String, html: String) {
        s3.putObject(
            {
                it.bucket(bucket).key(key).contentType("text/html; charset=utf-8")
                    .cacheControl("private, max-age=3600")
            },
            RequestBody.fromString(html),
        )
    }
}
