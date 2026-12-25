package platform.pos.api.platform

import org.apache.catalina.connector.Request
import org.apache.catalina.connector.Response
import org.apache.catalina.valves.ValveBase
import org.apache.coyote.ActionCode
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory
import org.springframework.boot.web.server.WebServerFactoryCustomizer
import org.springframework.stereotype.Component

/**
 * Whoever stopped in the middle of a request gets the answer, and then the connection is over.
 *
 * Tomcat alone would wait just as long again for the rest of the body, and also keep a second thread waiting for the
 * first one. A hundred of these requests would take all 200 threads of an instance.
 */
@Component
class BrokenRequestCustomizer : WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> {
    override fun customize(factory: ConfigurableTomcatWebServerFactory) = factory.addEngineValves(BrokenRequestValve())

    private class BrokenRequestValve : ValveBase(true) {
        override fun invoke(request: Request, response: Response) {
            next.invoke(request, response)
            val connection = request.coyoteRequest
            // Set when reading the body failed or took too long.
            if (connection.errorException != null) connection.action(ActionCode.DISABLE_SWALLOW_INPUT, null)
        }
    }
}
