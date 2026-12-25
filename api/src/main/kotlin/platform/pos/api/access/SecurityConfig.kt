package platform.pos.api.access

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.boot.session.autoconfigure.DefaultCookieSerializerCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.dao.DataAccessException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.ExceptionHandlingDsl
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.security.web.savedrequest.RequestCache
import org.springframework.transaction.TransactionException
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerExceptionResolver
import platform.pos.api.platform.UPTIME_ROUTE
import platform.pos.api.platform.problemOf
import tools.jackson.databind.json.JsonMapper

/** Which request needs what. A route that is not listed here is closed. */
@Configuration(proxyBeanMethods = false)
class SecurityConfig(private val json: JsonMapper) {
    @Bean
    @Order(1)
    fun tills(
        http: HttpSecurity,
        tokens: RegisterTokens,
        handlerExceptionResolver: HandlerExceptionResolver,
    ): SecurityFilterChain {
        http {
            securityMatcher("/api/register/**")
            // The till adds its token itself. A browser does not do that for a page of somebody else.
            csrf { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests {
                authorize(POST, "/api/register/v1/enrolment", permitAll)
                authorize("/api/register/v1/**", authenticated)
                authorize(anyRequest, denyAll)
            }
            addFilterBefore<AuthorizationFilter>(
                PrincipalFilter(handlerExceptionResolver) { bearerToken(it)?.let(tokens::find) },
            )
            exceptionHandling { answersAsProblems() }
        }
        return http.build()
    }

    @Bean
    @Order(2)
    fun office(
        http: HttpSecurity,
        sessions: OfficeSessions,
        handlerExceptionResolver: HandlerExceptionResolver,
    ): SecurityFilterChain {
        // Hands the page a cookie it can read, and expects the value back in a header.
        http.csrf { it.spa() }
        http {
            securityMatcher("/api/office/**")
            securityContext { requireExplicitSave = true }
            authorizeHttpRequests {
                authorize(POST, "/api/office/v1/session", permitAll)
                authorize(GET, "/api/office/v1/invitations/*", permitAll)
                authorize(POST, "/api/office/v1/invitations/*", permitAll)
                authorize("/api/office/v1/**", authenticated)
                authorize(anyRequest, denyAll)
            }
            addFilterBefore<AuthorizationFilter>(PrincipalFilter(handlerExceptionResolver, sessions::find))
            exceptionHandling { answersAsProblems() }
        }
        return http.build()
    }

    /** Health and metrics have a port of their own, which only the load balancer and Prometheus reach. */
    @Bean
    @Order(3)
    fun actuator(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher(EndpointRequest.toAnyEndpoint())
            authorizeHttpRequests { authorize(anyRequest, permitAll) }
        }
        return http.build()
    }

    @Bean
    @Order(4)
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

    /**
     * Spring would keep the request of every stranger in a session, to go on with it after the sign-in. The page does
     * that itself, and sessions are in the database: whoever likes could fill it, without an account.
     */
    @Bean
    fun requestCache(): RequestCache = NullRequestCache()

    /** 64 MiB and three rounds: about a quarter of a second, which nobody notices who signs in once. */
    @Bean
    fun passwordEncoder(): PasswordEncoder = Argon2PasswordEncoder(16, 32, 1, 1 shl 16, 3)

    /** Our ids are UUIDs, which a cookie takes as they are. What is not decoded cannot turn into something odd. */
    @Bean
    fun sessionCookieCustomizer() = DefaultCookieSerializerCustomizer { it.setUseBase64Encoding(false) }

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

    private fun bearerToken(request: HttpServletRequest): String? =
        request.getHeader(HttpHeaders.AUTHORIZATION)?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")
}

/** Puts the caller into the security context, and their ids into every line that is logged for the request. */
private class PrincipalFilter(
    private val problems: HandlerExceptionResolver,
    private val find: (HttpServletRequest) -> Principal?,
) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val principal =
            try {
                find(request)
            } catch (failure: DataAccessException) {
                problems.resolveException(request, response, null, failure)
                return
            } catch (failure: TransactionException) {
                problems.resolveException(request, response, null, failure)
                return
            }
        if (principal != null) {
            val authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, emptyList())
            SecurityContextHolder.setContext(SecurityContextImpl(authentication))
            MDC.put("merchantId", principal.merchantId.toString())
            MDC.put("callerId", principal.id.toString())
        }
        chain.doFilter(request, response)
    }
}
