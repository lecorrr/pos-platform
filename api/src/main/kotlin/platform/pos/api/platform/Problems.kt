package platform.pos.api.platform

import jakarta.validation.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.dao.NonTransientDataAccessResourceException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.transaction.TransactionException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.sql.SQLException

/**
 * An answer other than success, as RFC 9457 problem details. The code is for programs and never changes; the detail is
 * for people.
 */
class ApiProblem(
    val status: HttpStatus,
    val code: String,
    detail: String,
    val properties: Map<String, Any> = emptyMap(),
) : RuntimeException(detail) {
    companion object {
        fun badRequest(detail: String) = ApiProblem(HttpStatus.BAD_REQUEST, "bad-request", detail)

        /** Also for things of another merchant, so that nobody can find out which ids exist. */
        fun notFound(what: String) = ApiProblem(HttpStatus.NOT_FOUND, "not-found", "There is no such $what")

        fun conflict(code: String, detail: String, properties: Map<String, Any> = emptyMap()) =
            ApiProblem(HttpStatus.CONFLICT, code, detail, properties)

        fun ownersOnly() = ApiProblem(HttpStatus.FORBIDDEN, "owners-only", "Only an owner may do this")
    }
}

fun problemOf(
    status: HttpStatusCode,
    code: String,
    detail: String,
    properties: Map<String, Any> = emptyMap(),
): ProblemDetail = ProblemDetail.forStatusAndDetail(status, detail).apply {
    setProperty("code", code)
    properties.forEach(::setProperty)
}

/** For what Spring itself refuses. The code is the name of the status, such as method-not-allowed. */
fun problemOf(status: HttpStatusCode, detail: String): ProblemDetail = problemOf(status, codeOf(status), detail)

private fun codeOf(status: HttpStatusCode): String =
    HttpStatus.resolve(status.value())?.name?.lowercase()?.replace('_', '-') ?: "error"

fun internalProblem(): ProblemDetail =
    problemOf(HttpStatus.INTERNAL_SERVER_ERROR, "internal", "Something went wrong here. It was logged")

/** The database is away, or two transactions got in each other's way. Trying again is the right answer to both. */
fun isTransientDatabaseFailure(failure: Exception): Boolean =
    failure is TransientDataAccessException || failure is RecoverableDataAccessException ||
        failure is NonTransientDataAccessResourceException || failure is TransactionException

/** NUL in a text, which JSON can hold and PostgreSQL cannot (see [storable]), or a time in the year 300,000. */
private fun isUnstorable(failure: Exception): Boolean =
    failure is DataAccessException && (failure.mostSpecificCause as? SQLException)?.sqlState in setOf("22021", "22008")

@RestControllerAdvice
class ProblemHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler
    fun handle(problem: ApiProblem): ProblemDetail =
        problemOf(problem.status, problem.code, problem.message.orEmpty(), problem.properties)

    /** Parameters that break the contract. */
    @ExceptionHandler
    fun handle(violations: ConstraintViolationException): ProblemDetail = problemOf(
        HttpStatus.BAD_REQUEST,
        "bad-request",
        violations.constraintViolations.joinToString("; ") { "${it.propertyPath.last().name}: ${it.message}" },
    )

    @ExceptionHandler
    fun handle(failure: Exception): ResponseEntity<ProblemDetail> {
        if (isTransientDatabaseFailure(failure)) {
            log.warn("Transient database failure: {}", failure.message)
            return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(problemOf(HttpStatus.SERVICE_UNAVAILABLE, "try-again", "Please try again in a few seconds"))
        }
        if (isUnstorable(failure)) {
            val problem = ApiProblem.badRequest("A character in a text or the year of a date cannot be stored")
            return ResponseEntity.badRequest().body(handle(problem))
        }
        log.error("Request failed", failure)
        return ResponseEntity.internalServerError().body(internalProblem())
    }

    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? =
        answer(status, ex.bindingResult.fieldErrors.joinToString("; ") { "${it.field}: ${it.defaultMessage}" })

    override fun handleHttpMessageNotReadable(
        ex: HttpMessageNotReadableException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? = answer(status, "The body is not what the contract describes")

    private fun answer(status: HttpStatusCode, detail: String): ResponseEntity<Any> =
        ResponseEntity.status(status).body(problemOf(status, "bad-request", detail))

    /** What Spring itself answers, such as 405 or 415, gets a code too. */
    override fun createResponseEntity(
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any> {
        if (body is ProblemDetail && body.properties?.containsKey("code") != true) {
            body.setProperty("code", codeOf(statusCode))
        }
        return super.createResponseEntity(body, headers, statusCode, request)
    }
}
