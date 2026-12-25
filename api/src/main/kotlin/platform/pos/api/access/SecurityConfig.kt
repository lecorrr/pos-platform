package platform.pos.api.access

import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.ExceptionHandlingDsl
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import platform.pos.api.platform.UPTIME_ROUTE
import platform.pos.api.platform.problemOf
import tools.jackson.databind.json.JsonMapper

/** Which request needs what. A route that is not listed here is closed. */
@Configuration(proxyBeanMethods = false)
class SecurityConfig(private val json: JsonMapper) {
    /** Health and metrics have a port of their own, which only the load balancer and Prometheus reach. */
    @Bean
    @Order(1)
    fun actuator(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher(EndpointRequest.toAnyEndpoint())
            authorizeHttpRequests { authorize(anyRequest, permitAll) }
        }
        return http.build()
    }

    @Bean
    @Order(2)
    fun everythingElse(http: HttpSecurity): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize(GET, UPTIME_ROUTE, permitAll)
                authorize(anyRequest, denyAll)
            }
            exceptionHandling { answersAsProblems() }
        }
        return http.build()
    }

    private fun ExceptionHandlingDsl.answersAsProblems() {
        authenticationEntryPoint = AuthenticationEntryPoint { _, response, _ ->
            response.write(HttpStatus.UNAUTHORIZED, "not-signed-in", "Please sign in")
        }
        accessDeniedHandler = AccessDeniedHandler { _, response, denied ->
            response.write(HttpStatus.FORBIDDEN, "forbidden", denied.message ?: "Not allowed")
        }
    }

    private fun HttpServletResponse.write(status: HttpStatus, code: String, detail: String) {
        this.status = status.value()
        contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        outputStream.use { json.writeValue(it, problemOf(status, code, detail)) }
    }
}
