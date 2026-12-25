package platform.pos.api.platform

import org.springframework.boot.info.BuildProperties
import org.springframework.dao.DataAccessException
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** Where the check from outside asks. */
const val UPTIME_ROUTE = "/api/health"

/**
 * Answers the check from outside the network. It takes the way of every other request: CloudFront, the load balancer, an
 * instance and the database. The pipeline reads the version here, to see that the release has arrived.
 */
@RestController
class UptimeController(private val db: JdbcClient, private val build: BuildProperties) {
    data class Uptime(val status: String, val version: String?)

    @GetMapping(UPTIME_ROUTE)
    fun answer(): ResponseEntity<Uptime> = try {
        db.sql("SELECT 1").one<Int>()
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Uptime("UP", build.version))
    } catch (_: DataAccessException) {
        ResponseEntity.status(503).cacheControl(CacheControl.noStore()).body(Uptime("DOWN", build.version))
    }
}
