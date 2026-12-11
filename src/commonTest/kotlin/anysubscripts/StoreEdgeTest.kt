package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals

/** Runs what is dispatched to it only when told to, so a test can cancel a coroutine at an exact point. */
internal class ManualDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
    fun run() { while (queue.isNotEmpty()) queue.removeFirst().run() }
}

internal class StoreEdgeTest {

    private fun TestScope.store() = Store(StandardTestDispatcher(testScheduler))

    @Test
    fun `the root hears every change`() = runTest {
        val store = store()
        val seen = mutableListOf<Any?>()
        val job = launch { store.stream(Route(), BufferingPolicy.Unbounded).collect { seen += it } }
        advanceUntilIdle()

        store.set(Route("a", "b"), 1)
        advanceUntilIdle()
        store.set(Route("c"), 2)
        advanceUntilIdle()
        store.batch(listOf(Route("d", "e") to 3))
        advanceUntilIdle()
        store.transaction { set(Route("f"), 4) }
        advanceUntilIdle()
        job.cancel()

        assertEquals(
            listOf<Any?>(
                null,
                mapOf("a" to mapOf("b" to 1)),
                mapOf("a" to mapOf("b" to 1), "c" to 2),
                mapOf("a" to mapOf("b" to 1), "c" to 2, "d" to mapOf("e" to 3)),
                mapOf("a" to mapOf("b" to 1), "c" to 2, "d" to mapOf("e" to 3), "f" to 4),
            ),
            seen,
        )
    }

    @Test
    fun `cancelling a caller as stream returns does not leak its subscription`() = runTest {
        val store = store()
        val caller = ManualDispatcher()
        val job = launch(caller) { store.stream(Route("a")) }
        caller.run()
        testScheduler.runCurrent() // registered; the caller has yet to resume
        job.cancel()
        repeat(2) { caller.run(); advanceUntilIdle() }

        assertEquals(0, store.subscriptionCount())
    }
}
