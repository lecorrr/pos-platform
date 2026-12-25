package platform.pos.api.platform

import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Lets only a few do something at the same time, because each of them takes a lot of what everybody needs. The others
 * wait for their turn, but not for long and not too many, because whoever waits keeps a thread.
 */
class Bulkhead(maxConcurrent: Int, private val maxWait: Duration, private val refusal: () -> ApiProblem) {
    private val places = Semaphore(maxConcurrent, true)

    val waiting: Int get() = places.queueLength

    fun <T> execute(work: () -> T): T {
        val isThrough =
            waiting < MAX_WAITING && places.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS)
        if (!isThrough) throw refusal()
        try {
            return work()
        } finally {
            places.release()
        }
    }

    companion object {
        /** A quarter of the threads that Tomcat has. */
        const val MAX_WAITING = 50
    }
}
