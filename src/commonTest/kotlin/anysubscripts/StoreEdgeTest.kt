package anysubscripts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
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
    fun `a batch looks at each stream below its writes once however many writes it has`() = runTest {
        val count = 500
        val store = store()
        val seen = IntArray(count)
        val jobs = List(count) { launch { store.stream(Route("doc", "field $it", "x")).collect { _ -> seen[it]++ } } }
        val root = launch { store.stream(Route()).collect {} }
        advanceUntilIdle()

        store.batch(
            List(count) { Route("doc") to mapOf("draft" to it) } +
                List(count) { Route("doc", "field $it", "x") to -1 } +
                (Route("doc") to List(count) { "field $it" to mapOf("x" to it) }.toMap())
        )
        advanceUntilIdle()

        // The root, "doc", and a field and its "x" for each stream: not all of those again for each of the writes.
        assertEquals(2L + 2 * count, store.walked())
        assertTrue(seen.all { it == 2 }, "each stream hears the batch once")
        (jobs + root).forEach { it.cancel() }
    }

    @Test
    fun `a batch looks at nothing below a value it left as it was`() = runTest {
        val store = store()
        store.set(Route("doc"), mapOf("left" to List(100) { "field $it" to it }.toMap(), "written" to mapOf("x" to 0)))
        val heard = mutableListOf<Any?>()
        val jobs = List(100) { launch { store.stream(Route("doc", "left", "field $it")).drop(1).collect { value -> heard += value } } } +
            launch { store.stream(Route("doc", "written", "x")).drop(1).collect { heard += it } }
        advanceUntilIdle()

        store.batch(listOf(Route("doc") to (store.get(Route("doc")) as Map<*, *> + ("written" to mapOf("x" to 1)))))
        advanceUntilIdle()

        assertEquals(listOf<Any?>(1), heard)
        assertEquals(4L, store.walked()) // "doc", "left", "written" and its "x"
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `a stream hears a write only when its own value changes`() = runTest {
        val store = store()
        val document = mapOf("a" to 1, "b" to mapOf("c" to 2), "d" to listOf(3, 4))
        store.set(Route("doc"), document)
        val seen = mutableMapOf<Route, MutableList<Any?>>()
        val routes = listOf(Route(), Route("doc"), Route("doc", "a"), Route("doc", "b"), Route("doc", "b", "c"), Route("doc", "d", 1), Route("doc", "e"))
        val jobs = routes.map { route ->
            launch { store.stream(route, BufferingPolicy.Unbounded).collect { seen.getOrPut(route) { mutableListOf() } += it } }
        }
        advanceUntilIdle()
        seen.values.forEach { it.clear() }

        // The same values again, however they are written, tell nobody.
        store.set(Route("doc"), document.toMap())
        store.set(Route("doc", "b", "c"), 2)
        store.set(Route("doc", "e"), null)
        store.set(Route("doc", "d", 5), null)
        store.batch(listOf(Route("doc", "a") to 9, Route("doc", "a") to 1))
        store.transaction { set(Route("doc"), null); set(Route("doc"), document) }
        advanceUntilIdle()
        assertTrue(seen.values.all { it.isEmpty() }, "$seen")

        // A document written whole with one value changed tells that value's streams and those above it.
        val changed = document + ("a" to 5)
        store.set(Route("doc"), changed)
        advanceUntilIdle()
        assertEquals(
            mapOf<Route, List<Any?>>(
                Route() to listOf(mapOf("doc" to changed)),
                Route("doc") to listOf(changed),
                Route("doc", "a") to listOf(5),
            ),
            seen.filterValues { it.isNotEmpty() },
        )
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `a thousand streams of a document hear only the fields that change`() = runTest {
        val store = store()
        val document = List(1000) { "field $it" to it }.toMap()
        store.set(Route("doc"), document)
        var heard = 0
        val jobs = List(1000) { launch { store.stream(Route("doc", "field $it"), BufferingPolicy.Unbounded).collect { heard++ } } }
        advanceUntilIdle()
        heard = 0

        repeat(10) { store.set(Route("doc"), document + ("field 0" to -1 - it)) }
        advanceUntilIdle()

        assertEquals(10, heard)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `a map written with its keys in another order is a change`() = runTest {
        val store = store()
        store.set(Route("doc"), mapOf("m" to mapOf("a" to 1, "b" to 2), "n" to 1))
        val seen = mutableListOf<Any?>()
        val job = launch { store.stream(Route("doc", "m"), BufferingPolicy.Unbounded).collect { seen.add((it as Map<*, *>).keys.toList()) } }
        advanceUntilIdle()

        store.set(Route("doc"), mapOf("m" to mapOf("b" to 2, "a" to 1), "n" to 1))
        advanceUntilIdle()
        store.batch(listOf(Route("doc", "m") to mapOf("a" to 1, "b" to 2)))
        advanceUntilIdle()

        assertEquals(listOf<Any?>(listOf("a", "b"), listOf("b", "a"), listOf("a", "b")), seen)
        assertEquals(listOf("a", "b"), (store.get(Route("doc", "m")) as Map<*, *>).keys.toList())
        job.cancel()
    }
}
