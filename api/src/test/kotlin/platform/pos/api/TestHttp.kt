package platform.pos.api

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.InputStream
import java.net.CookieManager
import java.net.CookiePolicy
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

    /** One browser with its own cookies. */
    inner class Browser(private val forwardedFor: String = "198.51.100.7") {
        val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
        private val client: HttpClient = HttpClient.newBuilder().cookieHandler(cookies).build()

        fun get(path: String): Answer = send("GET", path, null)

        fun post(path: String, body: Any? = null): Answer = send("POST", path, body)

        fun put(path: String, body: Any): Answer = send("PUT", path, body)

        fun delete(path: String): Answer = send("DELETE", path, null)

        /** The items of a list, one page after the other until there is no next one. */
        fun everyPage(list: String): List<JsonNode> =
            generateSequence(get(list)) { page -> page["next"].asString(null)?.let { get("$list&after=$it") } }
                .flatMap { it["items"].values() }
                .toList()

        fun send(method: String, path: String, body: Any?, csrf: String? = csrfToken()): Answer {
            val headers = mapOf("X-Forwarded-For" to forwardedFor, "X-XSRF-TOKEN" to csrf)
            return send(client, method, "/api/office/v1$path", body, headers)
        }

        val sessionId: String get() = cookies.cookieStore.cookies.single { it.name == "SESSION" }.value

        fun csrfToken(): String? = cookies.cookieStore.cookies
            .firstOrNull { it.name == "XSRF-TOKEN" }
            ?.value
    }

    /** A till with its token. */
    inner class Till(private val token: String?) {
        private val client: HttpClient = HttpClient.newHttpClient()

        fun get(path: String): Answer = send("GET", path, null)

        fun post(path: String, body: Any): Answer = send("POST", path, body)

        fun put(path: String, body: Any): Answer = send("PUT", path, body)

        fun send(method: String, path: String, body: Any?): Answer =
            send(client, method, "/api/register/v1$path", body, mapOf("Authorization" to token?.let { "Bearer $it" }))

        /** Sends a body of unknown length. */
        fun stream(path: String, body: InputStream): Answer = send("POST", path, body)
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
                is InputStream -> HttpRequest.BodyPublishers.ofInputStream { body }
                else -> HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))
            }
        val response = client.send(request.method(method, content).build(), HttpResponse.BodyHandlers.ofString())
        val answer = if (response.body().isBlank()) json.missingNode() else json.readTree(response.body())
        // The contracts know optional fields, but none that may be null.
        check(!hasNull(answer)) { "$method $path answered with a null: $answer" }
        return Answer(response.statusCode(), answer, response.headers().map())
    }

    /** If the application hangs, the tests fail and say where, instead of hanging as well. */
    private fun request(path: String) =
        HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofMinutes(1))

    private fun hasNull(node: JsonNode): Boolean = node.isNull || node.values().any(::hasNull)

    companion object {
        val json: JsonMapper = JsonMapper.builder().build()
    }
}
