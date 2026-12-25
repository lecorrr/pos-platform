package platform.pos.api.platform

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerExceptionResolver

/**
 * Does for the filters what [ProblemHandler] does for the routes. The token of a till and the session of a person are
 * looked up in filters, and just then the database can be busy or away as well.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class ProblemFilter(private val handlerExceptionResolver: HandlerExceptionResolver) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        try {
            chain.doFilter(request, response)
        } catch (failure: RuntimeException) {
            when {
                !isTransientDatabaseFailure(failure) -> throw failure

                // Spring Session looks at the session once more at the very end. Nobody waits for that.
                response.isCommitted -> logger.warn("Transient database failure after the response: $failure")

                else -> {
                    response.resetBuffer()
                    handlerExceptionResolver.resolveException(request, response, null, failure) ?: throw failure
                }
            }
        }
    }
}
