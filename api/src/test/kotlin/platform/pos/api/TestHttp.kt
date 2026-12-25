package platform.pos.api

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Talks to the application as a browser or a till would, over HTTP and with JSON as text. */
class TestHttp(private val baseUrl: String) {
    data class Answer(val status: Int, val body: JsonNode, val headers: Map<String, List<String>>) {
        val code: String? get() = body.path("code").asString(null)

        operator fun get(name: String): JsonNode = body.path(name)
    }

    /** For answers that are no JSON. */
    fun text(path: String): String = HttpClient.newHttpClient()
        .send(request(path).build(), HttpResponse.BodyHandlers.ofString())
        .body()

    /** Neither a browser nor a till. */
    fun send(method: String, path: String, headers: Map<String, String?> = emptyMap()): Answer =
        send(HttpClient.newHttpClient(), method, path, null, headers)

    private fun send(
        client: HttpClient,
        method: String,
        path: String,
        body: Any?,
        headers: Map<String, String?>,
    ): Answer {
        val request = request(path)
        headers.forEach { (name, value) -> if (value != null) request.header(name, value) }
        if (body != null) request.header("Content-Type", "application/json")
        val content =
            when (body) {
                null -> HttpRequest.BodyPublishers.noBody()
                is String -> HttpRequest.BodyPublishers.ofString(body)
                else -> HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))
            }
        val response = client.send(request.method(method, content).build(), HttpResponse.BodyHandlers.ofString())
        val answer = if (response.body().isBlank()) json.missingNode() else json.readTree(response.body())
        return Answer(response.statusCode(), answer, response.headers().map())
    }

    /** If the application hangs, the tests fail and say where, instead of hanging as well. */
    private fun request(path: String) =
        HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofMinutes(1))

    companion object {
        val json: JsonMapper = JsonMapper.builder().build()
    }
}
