package platform.pos.register

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MovableClock(var now: Instant = Instant.parse("2026-12-01T15:00:00Z")) : Clock() {
    override fun instant() = now
    override fun getZone(): ZoneOffset = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId) = throw UnsupportedOperationException()
}
