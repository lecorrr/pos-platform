package platform.pos.api.platform

import jakarta.validation.constraints.Pattern
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.util.UUID

/**
 * Where customers find their receipts. It is a host of its own, because the pages show what merchants typed, and nobody
 * is signed in there.
 */
@Validated
@ConfigurationProperties("pos.receipts")
class ReceiptPages(@field:Pattern(regexp = "https?://[^/]+") val address: String) {
    fun of(merchantId: UUID) = "$address/$merchantId"
}
