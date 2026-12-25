package platform.pos.register

import java.util.Locale
import kotlin.math.absoluteValue

fun dollars(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    return "$sign$%,d.%02d".format(Locale.US, cents.absoluteValue / 100, cents.absoluteValue % 100)
}
