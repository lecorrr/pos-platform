package platform.pos.api.access

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/** @param proxies how many of ours add an address to X-Forwarded-For; on AWS CloudFront and the load balancer */
@ConfigurationProperties("pos.client-network")
data class ClientNetworkProperties(val proxies: Int)

/** From where a request comes. */
@Component
class ClientNetwork(private val properties: ClientNetworkProperties) {
    /**
     * Each proxy adds the address it was called from on the right. Whatever is further to the left was already there
     * when the request reached us, so the client may have made it up.
     */
    fun of(request: HttpServletRequest): String {
        val forwardedFor = request.getHeaders("X-Forwarded-For").toList().flatMap { it.split(',') }.map(String::trim)
        // Without a proxy the header says nothing that can be trusted, and the index is one past the end.
        val address = forwardedFor.getOrNull(forwardedFor.size - properties.proxies)
        return networkOf(address ?: request.remoteAddr)
    }

    /** An IPv6 customer has a whole /64 to choose addresses from, so that is what counts as one. */
    private fun networkOf(address: String): String {
        // A name cannot contain a colon, so nothing after this line asks a DNS server about what the header says.
        if (!address.contains(':')) return address
        val parsed = try {
            InetAddress.getByName(address)
        } catch (_: UnknownHostException) {
            return address
        }
        if (parsed !is Inet6Address) return address
        return parsed.address.take(8).joinToString("") { "%02x".format(it) } + "/64"
    }
}
