package platform.pos.shared

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * A secret that a till or a person shows to prove who they are. The database keeps only its hash.
 *
 * It is 256 random bits, so a plain SHA-256 is enough: there is nothing to guess. Passwords are another matter, see
 * the access package of the API.
 */
object SecretToken {
    private const val BYTES = 32
    private val random = SecureRandom()

    /** 43 characters that are safe in a URL. */
    fun random(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(BYTES).also(random::nextBytes))

    fun hash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
}
