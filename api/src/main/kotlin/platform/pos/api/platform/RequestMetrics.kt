package platform.pos.api.platform

import io.micrometer.common.KeyValue
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.stereotype.Component

/**
 * How requests are counted. The metrics name the route, and while the database is away a till fails before anybody knows
 * its route: when its token is looked up. Spring calls all of those "UNKNOWN", and the alarm about failing tills would
 * miss the worst day of all. So whatever fails that early is counted for the API it was meant for.
 */
@Component
class RequestMetrics : DefaultServerRequestObservationConvention() {
    override fun uri(context: ServerRequestObservationContext): KeyValue {
        val failedEarly = context.pathPattern == null && (context.response?.status ?: 0) >= 500
        val api = listOf(REGISTER_API, OFFICE_API).firstOrNull {
            context.carrier?.requestURI.orEmpty().startsWith("$it/")
        }
        return if (failedEarly && api != null) KeyValue.of("uri", "$api/**") else super.uri(context)
    }
}
