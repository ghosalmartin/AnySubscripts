package anysubscripts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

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

    @Test
    fun `overlapping transactions from different callers stay separate`() = runTest {
        val store = store()
        val a = CompletableDeferred<Unit>()
        val b = CompletableDeferred<Unit>()
        val failing = async {
            runCatching { store.transaction { set(Route("a"), 1); a.await(); throw IllegalStateException("A") } }
        }
        advanceUntilIdle()
        launch { store.transaction { set(Route("b"), 2); b.await() } }
        advanceUntilIdle()
        store.set(Route("c"), 3) // outside any transaction: applies straight away
        assertEquals<Any?>(mapOf("c" to 3), store.get())

        a.complete(Unit)
        advanceUntilIdle()
        b.complete(Unit)
        advanceUntilIdle()

        assertTrue(failing.await().isFailure)
        assertEquals<Any?>(mapOf("c" to 3, "b" to 2), store.get())
    }

    @Test
    fun `coroutines started inside a transaction join it`() = runTest {
        val store = store()
        store.transaction {
            coroutineScope {
                launch { set(Route("a"), 1) }
                launch { set(Route("b"), 2) }
            }
            assertEquals(null, get())
        }
        assertEquals<Any?>(mapOf("a" to 1, "b" to 2), store.get())
    }

    @Test
    fun `turning a map into a list tells what was in the map`() = runTest {
        val store = store()
        store.set(Route("a", "k"), 1)
        val seen = mutableListOf<Any?>()
        val job = launch { store.stream(Route("a", "k"), BufferingPolicy.Unbounded).collect { seen += it } }
        advanceUntilIdle()

        store.set(Route(Location.Key("a"), Location.Index(0)), "x")
        advanceUntilIdle()

        assertEquals(listOf<Any?>(1, null), seen)
        job.cancel()
    }

    @Test
    fun `turning a list into a map in a batch tells what was in the list`() = runTest {
        val store = store()
        store.set(Route(Location.Key("a"), Location.Index(0)), "x")
        val seen = mutableListOf<Any?>()
        val untouched = mutableListOf<Any?>()
        val job = launch { store.stream(Route(Location.Key("a"), Location.Index(0)), BufferingPolicy.Unbounded).collect { seen += it } }
        val other = launch { store.stream(Route("b"), BufferingPolicy.Unbounded).collect { untouched += it } }
        advanceUntilIdle()

        store.batch(listOf(Route("a", "k") to 1))
        advanceUntilIdle()

        assertEquals(listOf<Any?>("x", null), seen)
        assertEquals(listOf<Any?>(null), untouched)
        job.cancel()
        other.cancel()
    }

    @Test
    fun `a route nobody streams any more is forgotten`() = runTest {
        val store = store()
        val job = launch { store.stream(Route("a", "b", "c")).collect {} }
        advanceUntilIdle()
        job.cancel()
        advanceUntilIdle()

        assertEquals(0, store.subscriptionCount())
        assertEquals(null, store.subscriptionTree().getTree(listOf(Location.Key("a"))))
    }

    @Test
    fun `a batch walks the streams below its writes once however many writes it has`() = runTest {
        suspend fun batch(count: Int): Duration {
            val store = store()
            val seen = IntArray(count)
            val jobs = List(count) { launch { store.stream(Route("doc", "field $it", "x")).collect { _ -> seen[it]++ } } }
            advanceUntilIdle()
            val updates = List(count) { Route("doc") to mapOf("field $it" to mapOf("x" to it)) }
            val elapsed = measureTime { store.batch(updates) }
            advanceUntilIdle()
            jobs.forEach { it.cancel() }
            assertTrue(seen.all { it == 2 }, "each stream hears the batch once")
            return elapsed
        }

        // Eight times the writes and the streams take about eight times as long; walking every stream for every write,
        // sixty-four.
        val small = (1..3).minOf { batch(250) }
        val large = (1..3).minOf { batch(2000) }
        assertTrue(large < small * 30, "250 writes over 250 streams took $small, 2000 over 2000 took $large")
    }
}
