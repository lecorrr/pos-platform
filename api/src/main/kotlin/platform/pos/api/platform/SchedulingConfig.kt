package platform.pos.api.platform

import org.slf4j.LoggerFactory
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class SchedulingConfig {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Whatever runs in the background comes round again, so trouble with the database is a line and not an error. */
    @Bean
    fun schedulerErrorHandling() = ThreadPoolTaskSchedulerCustomizer { scheduler ->
        scheduler.setErrorHandler { failure ->
            if (failure is Exception && isTransientDatabaseFailure(failure)) {
                log.warn("Transient database failure in the background: {}", failure.message)
            } else {
                log.error("A task in the background failed", failure)
            }
        }
    }
}
