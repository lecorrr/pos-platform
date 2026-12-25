package platform.pos.api.platform

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerMapping
import java.util.UUID

/**
 * One line per request. It names the route and not the address, because an address can hold a receipt token, an
 * invitation or a phone number.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestLog : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val start = System.nanoTime()
        val requestId = UUID.randomUUID().toString()
        response.setHeader("X-Request-Id", requestId)
        MDC.put("requestId", requestId)
        try {
            chain.doFilter(request, response)
        } finally {
            log
                .atInfo()
                .addKeyValue("method", request.method)
                .addKeyValue("route", request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) ?: "none")
                .addKeyValue("status", response.status)
                .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
                .log("request")
            MDC.clear()
        }
    }
}
