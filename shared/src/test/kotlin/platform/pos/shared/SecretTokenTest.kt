package platform.pos.shared

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SecretTokenTest {
    @Test
    fun `is long, safe in a URL and never the same`() {
        val tokens = List(1_000) { SecretToken.random() }

        assertThat(tokens).allMatch { it.matches(Regex("[A-Za-z0-9_-]{43}")) }.doesNotHaveDuplicates()
    }

    @Test
    fun `has a hash that depends on nothing else`() {
        // The SHA-256 of "abc", from FIPS 180-4.
        assertThat(SecretToken.hash("abc"))
            .asHexString()
            .isEqualToIgnoringCase("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }
}
