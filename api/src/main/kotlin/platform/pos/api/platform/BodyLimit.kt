package platform.pos.api.platform

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerExceptionResolver

/** The largest honest request is a list of 5000 products, about a megabyte. Nothing larger is read into memory. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class BodyLimit(private val handlerExceptionResolver: HandlerExceptionResolver) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // Without a length the size would only be known after reading it all.
        val tooLarge =
            request.contentLengthLong > MAX_BYTES || request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null
        if (tooLarge) {
            val problem =
                ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "body-too-large", "At most 4 MB, and with a Content-Length")
            handlerExceptionResolver.resolveException(request, response, null, problem)
        } else {
            chain.doFilter(request, response)
        }
    }

    private companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
    }
}
