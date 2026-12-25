package platform.pos.api

import org.assertj.core.api.Assertions.assertThat
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

private val client = HttpClient.newHttpClient()

/** A line of a settlement file. */
fun settled(ref: String, cents: Long, day: String) = "$ref,$day,${BigDecimal.valueOf(cents, 2)},0.30"

/** The lines for payments that are paid out as the tills recorded them. */
fun paidOut(day: String, vararg payments: Entry) =
    payments.map { settled(it.processorRef, if (it.kind == "REFUND") -it.totalCents else it.totalCents, day) }

/** Sends a file the real way and waits until the server has read it. */
fun Shop.upload(lines: List<String>, name: String = "payout.csv"): JsonNode {
    val content = (listOf("processor_ref,settled_on,amount,fee") + lines).joinToString("\n")
    val upload = owner.post("/settlements", mapOf("fileName" to name, "sizeBytes" to content.length))
    assertThat(upload.status).isEqualTo(201)
    assertThat(put(upload.body, content)).isEqualTo(200)
    return TestAws.eventually {
        owner.get("/settlements?limit=200")["items"].values()
            .single { it["settlementId"] == upload["settlementId"] }
            .takeIf { it["state"].asString() != "WAITING" }
    }
}

/** What a browser does with the answer. */
fun put(upload: JsonNode, content: String): Int {
    val request = HttpRequest.newBuilder(URI.create(upload["url"].asString()))
        .method(upload["method"].asString(), HttpRequest.BodyPublishers.ofString(content))
    upload["headers"].properties().forEach { (name, value) -> request.header(name, value.asString()) }
    return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
}
