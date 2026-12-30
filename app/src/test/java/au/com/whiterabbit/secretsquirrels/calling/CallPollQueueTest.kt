package au.com.whiterabbit.secretsquirrels.calling

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executor

class CallPollQueueTest {
    private val tasks = ArrayDeque<Runnable>()
    private val worker = Executor { tasks.addLast(it) }
    private val polls = CallPollQueue(worker)

    @Test fun slowPollDoesNotBuildAQueueAheadOfAnAnswer() {
        polls.follow("a")
        val events = mutableListOf<String>()
        polls.request {
            events.add("poll")
            repeat(32) { polls.request { error("duplicate while running") } }
            worker.execute { events.add("answer") }
        }
        repeat(20) { polls.request { error("duplicate while waiting") } }
        tasks.removeFirst().run()
        polls.request { events.add("next") }
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        assertEquals(listOf("poll", "answer", "next"), events)
    }

    @Test fun obsoleteRequestsAreSkipped() {
        polls.follow("a")
        polls.request { error("obsolete call") }
        polls.follow("b")
        tasks.removeFirst().run()
        polls.request { error("connected or ended") }
        polls.follow(null)
        tasks.removeFirst().run()
        polls.request { error("idle") }
        assertEquals(0, tasks.size)
    }

    @Test fun failedPollReleasesSlot() {
        polls.follow("a")
        polls.request { error("sync failed") }
        runCatching { tasks.removeFirst().run() }
        polls.request { }
        assertEquals(1, tasks.size)
    }
}
