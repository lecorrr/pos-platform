package platform.pos.api.platform

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class BulkheadTest {
    private val refusal = ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "try-again", "Too many at once")
    private val end = CountDownLatch(1)
    private val inside = AtomicInteger()

    private fun bulkhead(maxWait: Duration) = Bulkhead(maxConcurrent = 2, maxWait) { refusal }

    /** They go in, if there is room, and stay until the end. */
    private fun Bulkhead.send(people: Int): List<Thread> = List(people) {
        Thread.startVirtualThread {
            execute {
                inside.incrementAndGet()
                end.await()
            }
        }
    }

    @Test
    fun `only a few are inside, and the others get their turn`() {
        val bulkhead = bulkhead(maxWait = Duration.ofMinutes(1))
        val people = bulkhead.send(5)

        await().until { bulkhead.waiting == 3 }
        assertThat(inside).hasValue(2)

        end.countDown()
        people.forEach { it.join() }
        assertThat(inside).hasValue(5)
    }

    @Test
    fun `nobody waits for ever`() {
        val bulkhead = bulkhead(maxWait = Duration.ofMillis(10))
        bulkhead.send(2)
        await().until { inside.get() == 2 }

        assertThatThrownBy { bulkhead.execute { } }.isSameAs(refusal)
        end.countDown()
    }

    @Test
    fun `when many are waiting already, the next one hears it at once`() {
        val bulkhead = bulkhead(maxWait = Duration.ofMinutes(1))
        bulkhead.send(2 + Bulkhead.MAX_WAITING)
        await().until { bulkhead.waiting == Bulkhead.MAX_WAITING }

        assertThatThrownBy { bulkhead.execute { } }.isSameAs(refusal)
        end.countDown()
    }

    @Test
    fun `whoever fails inside makes room all the same`() {
        val bulkhead = bulkhead(maxWait = Duration.ofMillis(10))

        repeat(3) { assertThatThrownBy { bulkhead.execute { error("broken") } }.hasMessage("broken") }

        assertThat(bulkhead.execute { "in" }).isEqualTo("in")
    }
}
