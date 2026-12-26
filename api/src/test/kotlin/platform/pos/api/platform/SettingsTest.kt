package platform.pos.api.platform

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.io.ClassPathResource
import platform.pos.api.TestHttp

/** Spring ignores a setting that it does not know without a word, and each of its versions gives some a new name. */
class SettingsTest {
    @Test
    fun `every setting has a name that this version of Spring knows`() {
        val ours = YamlPropertySourceLoader().load("ours", ClassPathResource("application.yaml"))
            .flatMap { (it as EnumerablePropertySource<*>).propertyNames.toList() }
            // The application does not start if one of its own is missing.
            .filterNot { it.startsWith("pos.") }
        val known = javaClass.classLoader.getResources("META-INF/spring-configuration-metadata.json").asSequence()
            .flatMap { list -> list.openStream().use(TestHttp.json::readTree)["properties"].values() }
            .filterNot { it.has("deprecation") }
            .map { it["name"].asString() }
            .toSet()

        assertThat(ours).hasSizeGreaterThan(30)
        assertThat(ours.filter { setting -> known.none { setting == it || setting.startsWith("$it.") } }).isEmpty()
    }
}
