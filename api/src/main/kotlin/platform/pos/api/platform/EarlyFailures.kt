package platform.pos.api.platform

import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.webmvc.error.ErrorController
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Answers what failed before it reached a route. Spring's firewall, for instance, refuses an address with a semicolon.
 * Without this, Spring would answer in a format of its own, and a browser with a page.
 */
@RestController
class EarlyFailures : ErrorController {
    @RequestMapping("/error")
    fun answer(request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        val status = HttpStatus.valueOf(request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) as Int)
        // Tomcat has logged what was thrown.
        val problem = if (status.is5xxServerError) internalProblem() else problemOf(status, "The request was refused")
        return ResponseEntity.status(status).body(problem)
    }
}
