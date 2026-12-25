package platform.pos.api.platform

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class TimeConfig {
    /** Nothing else asks the system for the time, so tests can set it. */
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
