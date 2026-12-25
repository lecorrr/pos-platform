package platform.pos.api.access

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.Shop.Companion.PASSWORD
import platform.pos.api.TestClock
import java.net.URI
import java.time.Duration

@ResourceLock("clock")
class OfficeAccessTest : ApiTest() {
    @Test
    fun `a new owner chooses a password and signs in`() {
        val shop = Shop(http)

        val me = shop.owner.get("/session")

        assertThat(me.status).isEqualTo(200)
        assertThat(me["role"].asString()).isEqualTo("OWNER")
        assertThat(me["merchantName"].asString()).isEqualTo("Hudson Outfitters")
        assertThat(me["email"].asString()).isEqualTo(shop.ownerEmail)
    }

    @Test
    fun `the session cookie is out of reach of scripts and of other sites`() {
        val shop = Shop(http)
        val browser = http.Browser().also { it.get("/session") }

        val answer = browser.post("/session", mapOf("email" to shop.ownerEmail, "password" to PASSWORD))

        val cookie = answer.headers.getValue("set-cookie").single { it.startsWith("SESSION=") }
        assertThat(cookie).contains("HttpOnly").contains("SameSite=Strict")
    }

    @Test
    fun `a wrong password and an unknown address get the same answer`() {
        val shop = Shop(http)
        val browser = http.Browser("198.51.100.20").also { it.get("/session") }

        val wrong = browser.post("/session", mapOf("email" to shop.ownerEmail, "password" to "eight green umbrellas"))
        val unknown = browser.post("/session", mapOf("email" to "nobody@example.com", "password" to PASSWORD))

        assertThat(wrong.status).isEqualTo(401)
        assertThat(wrong.body).isEqualTo(unknown.body)
    }

    @Test
    fun `a request without the token from the cookie is refused`() {
        val shop = Shop(http)

        assertThat(shop.owner.send("DELETE", "/session", null, csrf = null).status).isEqualTo(403)
        assertThat(shop.owner.get("/session").status).isEqualTo(200)
    }

    @Test
    fun `signing out ends the session on the server`() {
        val shop = Shop(http)
        val copy = http.Browser().also { it.cookies.cookieStore.add(URI("http://localhost"), sessionCookie(shop)) }
        assertThat(copy.get("/session").status).isEqualTo(200)

        assertThat(shop.owner.delete("/session").status).isEqualTo(204)

        assertThat(copy.get("/session").status).isEqualTo(401)
    }

    @ParameterizedTest
    @ValueSource(strings = [NUL_IN_BASE64, "00000000-0000-0000-0000-000000000000", "%", "x"])
    fun `a made-up cookie is no session`(cookie: String) {
        val answer = http.send("GET", "/api/office/v1/session", mapOf("Cookie" to "SESSION=$cookie"))

        assertThat(answer.status).isEqualTo(401)
    }

    @Test
    fun `a session ends after twelve hours, however busy it was`() {
        val shop = Shop(http)

        TestClock.later(Duration.ofHours(11)) { assertThat(shop.owner.get("/session").status).isEqualTo(200) }
        TestClock.later(Duration.ofHours(13)) { assertThat(shop.owner.get("/session").status).isEqualTo(401) }
    }

    private fun sessionCookie(shop: Shop) = shop.owner.cookies.cookieStore.cookies
        .single { it.name == "SESSION" }

    private companion object {
        /** PostgreSQL has no place for this character in a text, and refuses to look for one. */
        const val NUL_IN_BASE64 = "AA=="
    }
}
