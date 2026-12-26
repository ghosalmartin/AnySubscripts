package anysubscripts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retry
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Leaving, failing and remapping at awkward moments. */
internal class PondEdgeTest {

    /** A geyser whose mapping and documents the test supplies, counting the document streams being collected. */
    private class Docs(
        val mapping: (Route) -> Flow<Pair<String, Route>?> = { flowOf("doc" to it.take(1)) },
        val gush: (String) -> Flow<Any?>,
    ) : Geyser<String> {
        var active = 0
        override fun stream(gush: String): Flow<Any?> = gush(gush).onStart { active++ }.onCompletion { active-- }
        override fun source(route: Route) = mapping(route)
    }

    private fun TestScope.pond(docs: Docs) = Pond(docs, StandardTestDispatcher(testScheduler))

    @Test
    fun `leaving before the first value releases the document`() = runTest {
        val docs = Docs(gush = { flow { awaitCancellation() } })
        val pond = pond(docs)
        val job = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()
        assertEquals(1, pond.referenceCount("doc"))

        job.cancel()
        advanceUntilIdle()

        assertNull(pond.referenceCount("doc"))
        assertEquals(0, docs.active)
    }

    @Test
    fun `leaving before the first value releases the document after its grace period`() = runTest {
        val doc = MutableSharedFlow<Any?>(extraBufferCapacity = 16)
        val docs = Docs(gush = { doc })
        val pond = pond(docs)
        pond.setCancellingGracePeriod(1.seconds)
        val job = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()
        doc.emit(mapOf("red" to 1))
        advanceTimeBy(10.seconds)
        advanceUntilIdle()

        assertNull(pond.referenceCount("doc"))
        assertEquals(0, docs.active)
    }

    @Test
    fun `switching back to a document while another is pending follows the current mapping`() = runTest {
        val mapping = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val flows = mapOf("A" to MutableSharedFlow<Any?>(extraBufferCapacity = 16), "B" to MutableSharedFlow(extraBufferCapacity = 16))
        val pond = pond(Docs({ mapping }, { flows.getValue(it) }))
        val seen = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("x", "sub", "v"), BufferingPolicy.Unbounded).collect { seen += it } }

        mapping.emit("A" to Route("x")); advanceUntilIdle()
        flows.getValue("A").emit(mapOf("sub" to mapOf("v" to 1))); advanceUntilIdle()
        mapping.emit("B" to Route("x", "sub")); advanceUntilIdle()
        mapping.emit("A" to Route("x")); advanceUntilIdle()
        flows.getValue("B").emit(mapOf("v" to 2)); advanceUntilIdle()

        assertEquals(1, pond.referenceCount("A"))
        assertNull(pond.referenceCount("B"))
        flows.getValue("A").emit(mapOf("sub" to mapOf("v" to 3))); advanceUntilIdle()
        assertEquals(3, seen.last())
        job.cancel()
    }

    @Test
    fun `switching away and back at the same route keeps the count right`() = runTest {
        val mapping = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val flows = mapOf("A" to MutableSharedFlow<Any?>(extraBufferCapacity = 16), "B" to MutableSharedFlow(extraBufferCapacity = 16))
        val pond = pond(Docs({ mapping }, { flows.getValue(it) }))
        val seen = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("doc", "v"), BufferingPolicy.Unbounded).collect { seen += it } }

        mapping.emit("A" to Route("doc")); advanceUntilIdle()
        flows.getValue("A").emit(mapOf("v" to 1)); advanceUntilIdle()
        mapping.emit("B" to Route("doc")); advanceUntilIdle()
        mapping.emit("A" to Route("doc")); advanceUntilIdle()
        flows.getValue("A").emit(mapOf("v" to 2)); advanceUntilIdle()
        assertEquals(1, pond.referenceCount("A"))

        val other = launch { pond.stream(Route("doc", "w")).collect {} }
        advanceUntilIdle()
        assertEquals(2, pond.referenceCount("A"))
        other.cancel(); advanceUntilIdle()
        assertEquals(1, pond.referenceCount("A"))

        flows.getValue("A").emit(mapOf("v" to 3)); advanceUntilIdle()
        assertEquals(listOf<Any?>(1, 2, 3), seen)
        job.cancel()
    }

    @Test
    fun `a subscriber leaving late after a failure does not cancel the retried document`() = runTest {
        val failure = CompletableDeferred<Unit>()
        val second = MutableSharedFlow<Any?>(replay = 1, extraBufferCapacity = 16)
        var attempts = 0
        val pond = pond(Docs(gush = {
            attempts += 1
            if (attempts == 1) flow { emit(mapOf("red" to 1, "blue" to 1)); failure.await(); throw IllegalStateException("gone") } else second
        }))
        val late = ManualDispatcher()
        val reds = mutableListOf<Any?>()
        val retrying = launch { pond.stream(Route("doc", "red"), BufferingPolicy.Unbounded).retry(1).collect { reds += it } }
        launch(late) { pond.stream(Route("doc", "blue")).catch { }.collect { } }
        repeat(20) { late.run(); advanceUntilIdle() }
        assertEquals(2, pond.referenceCount("doc"))

        second.emit(mapOf("red" to 2))
        failure.complete(Unit); advanceUntilIdle() // the retrying subscriber holds a fresh document; the other has yet to leave
        repeat(20) { late.run(); advanceUntilIdle() }

        assertEquals(1, pond.referenceCount("doc"))
        second.emit(mapOf("red" to 3)); advanceUntilIdle()
        assertEquals(3, reds.last())
        retrying.cancel()
    }

    @Test
    fun `a timeout inside the document stream fails its subscribers`() = runTest {
        val pond = pond(Docs(gush = { flow { emit(mapOf("red" to 1)); withTimeout(1000) { awaitCancellation() } } }))
        val errors = mutableListOf<Throwable>()
        launch { pond.stream(Route("doc", "red")).catch { errors += it }.collect { } }
        advanceUntilIdle()

        assertEquals(1, errors.size)
        assertNull(pond.referenceCount("doc"))
    }

    @Test
    fun `a timeout inside the mapping fails the subscriber`() = runTest {
        val pond = pond(Docs(mapping = { flow { withTimeout(1000) { awaitCancellation() } } }, gush = { flowOf(1) }))
        val errors = mutableListOf<Throwable>()
        launch { pond.stream(Route("doc", "red")).catch { errors += it }.collect { } }
        advanceUntilIdle()

        assertEquals(1, errors.size)
    }

    @Test
    fun `one document at two routes is streamed once to both`() = runTest {
        val doc = MutableSharedFlow<Any?>(extraBufferCapacity = 16)
        val docs = Docs(gush = { doc })
        val pond = pond(docs)
        val a = mutableListOf<Any?>()
        val b = mutableListOf<Any?>()
        val first = launch { pond.stream(Route("a", "x")).collect { a += it } }
        advanceUntilIdle()
        val second = launch { pond.stream(Route("b", "x")).collect { b += it } }
        advanceUntilIdle()

        doc.emit(mapOf("x" to 1)); advanceUntilIdle()
        assertEquals(listOf<Any?>(1), a)
        assertEquals(listOf<Any?>(1), b)
        assertEquals(1, docs.active)

        val third = launch { pond.stream(Route("c", "x")).collect {} }
        advanceUntilIdle()
        assertEquals(1, pond.store.get(Route("c", "x"))) // a route added later gets the document's current value

        first.cancel(); second.cancel(); third.cancel(); advanceUntilIdle()
        assertEquals(0, docs.active)
    }

    @Test
    fun `a document that completes ends its subscribers with its last value`() = runTest {
        val pond = pond(Docs(gush = { flowOf(mapOf("red" to 1), mapOf("red" to 2)) }))
        val reds = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("doc", "red")).collect { reds += it } }
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertEquals(2, reds.last())
        assertNull(pond.referenceCount("doc"))
    }

    @Test
    fun `a document that completes without a value ends its subscribers`() = runTest {
        val pond = pond(Docs(gush = { emptyFlow() }))
        val reds = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("doc", "red")).collect { reds += it } }
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertEquals(listOf<Any?>(null), reds)
    }

    @Test
    fun `a failure is delivered as itself`() = runTest {
        val pond = pond(Docs(gush = { flow { throw IllegalStateException("gone") } }))
        var error: Throwable? = null
        launch { pond.stream(Route("doc", "red")).catch { error = it }.collect { } }
        advanceUntilIdle()

        assertIs<IllegalStateException>(error)
    }

    @Test
    fun `a route mapped to null ends its stream after the values still on their way`() = runTest {
        val mapping = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val doc = MutableSharedFlow<Any?>(extraBufferCapacity = 16)
        val pond = pond(Docs(mapping = { mapping }, gush = { doc }))
        val seen = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("doc", "red"), BufferingPolicy.Unbounded).collect { seen += it } }
        mapping.emit("doc" to Route("doc"))
        advanceUntilIdle()
        doc.emit(mapOf("red" to 1))
        advanceUntilIdle()

        doc.emit(mapOf("red" to 2))
        doc.emit(mapOf("red" to 3))
        mapping.emit(null)
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertEquals<List<Any?>>((1..seen.size).toList(), seen)
        assertNull(pond.store.get(Route("doc"))) // and with nobody streaming it, the document is gone
    }

    @Test
    fun `a document that completes delivers every value to an unbounded subscriber`() = runTest {
        val pond = pond(Docs(gush = { flowOf(mapOf("red" to 1), mapOf("red" to 2), mapOf("red" to 3)) }))
        val seen = mutableListOf<Any?>()
        launch { pond.stream(Route("doc", "red"), BufferingPolicy.Unbounded).collect { seen += it } }
        advanceUntilIdle()

        assertEquals(3, seen.last())
        assertEquals<List<Any?>>((seen.first() as Int..3).toList(), seen)
    }

    @Test
    fun `a stream read inside a transaction sees the document`() = runTest {
        val pond = pond(Docs(gush = { flow { emit(mapOf("x" to 1)); awaitCancellation() } }))
        val first = launch { pond.stream(Route("a", "x")).collect {} }
        advanceUntilIdle()

        var read: Any? = null
        pond.store.transaction { read = pond.stream(Route("c", "x")).first() }

        assertEquals(1, read)
        first.cancel()
    }

    @Test
    fun `a document that throws as it is cancelled fails nobody`() = runTest {
        val pond = pond(Docs(gush = { flow { emit(mapOf("red" to 1)); try { awaitCancellation() } finally { throw IllegalStateException("close failed") } } }))
        val job = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()

        assertNull(pond.referenceCount("doc"))
    }

    @Test
    fun `a route handed to another document while one writes keeps the new document`() = runTest {
        val docs = mapOf("A" to MutableSharedFlow<Any?>(extraBufferCapacity = 16), "B" to MutableSharedFlow(extraBufferCapacity = 16))
        val second = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val pond = pond(Docs(mapping = { route ->
            when (route.first()) {
                Location.Key("r2") -> second
                Location.Key("b") -> flowOf("B" to Route("b"))
                else -> flowOf("A" to Route("r1"))
            }
        }, gush = { docs.getValue(it) }))
        val held = launch { pond.stream(Route("r1", "x")).collect {} }
        val other = launch { pond.stream(Route("b", "x")).collect {} }
        second.emit("A" to Route("r2"))
        advanceUntilIdle()
        val seen = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("r2", "x"), BufferingPolicy.Unbounded).collect { seen += it } }
        docs.getValue("A").emit(mapOf("x" to "A1"))
        advanceUntilIdle()
        docs.getValue("B").emit(mapOf("x" to "B1"))
        advanceUntilIdle()

        docs.getValue("A").emit(mapOf("x" to "A2"))
        second.emit("B" to Route("r2"))
        advanceUntilIdle()

        assertEquals("B1", pond.store.get(Route("r2", "x")))
        assertEquals("B1", seen.last())
        listOf(held, other, job).forEach { it.cancel() }
    }

    @Test
    fun `a document at several routes is copied into the store once`() = runTest {
        var copies = 0
        val document = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() = mapOf("x" to 1).entries.also { copies++ }
        }
        val doc = MutableSharedFlow<Any?>(extraBufferCapacity = 16)
        val pond = pond(Docs(gush = { doc }))
        val jobs = listOf("a", "b", "c").map { launch { pond.stream(Route(it, "x")).collect {} } }
        advanceUntilIdle()

        doc.emit(document); advanceUntilIdle()
        val late = launch { pond.stream(Route("d", "x")).collect {} }
        advanceUntilIdle()

        assertEquals(listOf<Any?>(1, 1, 1, 1), listOf("a", "b", "c", "d").map { pond.store.get(Route(it, "x")) })
        assertEquals(1, copies)
        (jobs + late).forEach { it.cancel() }
    }

    @Test
    fun `a document at several routes is written to the store in one hop`() = runTest {
        val test = StandardTestDispatcher(testScheduler)
        var hops = 0
        val counting = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { hops++; test.dispatch(context, block) }
        }
        val doc = MutableSharedFlow<Any?>(extraBufferCapacity = 16)
        val pond = Pond(Docs(gush = { doc }), test, Store(counting))
        val seen = mutableListOf<Any?>()
        val jobs = listOf("a", "b", "c").map { launch { pond.stream(Route(it, "x")).collect { value -> seen += value } } }
        advanceUntilIdle()
        doc.emit(mapOf("x" to 1)); advanceUntilIdle()
        hops = 0

        doc.emit(mapOf("x" to 2)); advanceUntilIdle()

        assertEquals(listOf<Any?>(1, 1, 1, 2, 2, 2), seen)
        assertEquals(1, hops)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `coming back within the grace period leaves no timer waiting`() = runTest {
        val docs = Docs(gush = { flow { emit(mapOf("red" to 1)); awaitCancellation() } })
        val pond = pond(docs)
        pond.setCancellingGracePeriod(5.seconds)

        repeat(10) {
            val job = launch { pond.stream(Route("doc", "red")).collect {} }
            testScheduler.runCurrent()
            job.cancel()
            testScheduler.runCurrent()
        }
        val back = launch { pond.stream(Route("doc", "red")).collect {} }
        testScheduler.runCurrent()
        val now = testScheduler.currentTime
        advanceUntilIdle()

        assertEquals(now, testScheduler.currentTime) // nothing was left to wait for
        assertEquals(1, pond.referenceCount("doc"))
        assertEquals(1, docs.active)
        back.cancel()
    }

    @Test
    fun `a document nobody streams any more leaves the store`() = runTest {
        val pond = pond(Docs(mapping = { flowOf(it.first().toString() to it.take(1)) }, gush = { id -> flow { emit(mapOf("id" to id)); awaitCancellation() } }))

        repeat(200) { assertEquals<Any?>("doc $it", pond.stream(Route("doc $it", "id")).first()) }
        val held = launch { pond.stream(Route("held", "id")).collect {} }
        advanceUntilIdle()

        assertEquals<Any?>(mapOf("held" to mapOf("id" to "held")), pond.store.get())
        held.cancel()
        advanceUntilIdle()
        assertNull(pond.store.get())
    }

    @Test
    fun `a released document stays in the store for its grace period`() = runTest {
        val pond = pond(Docs(gush = { flow { emit(mapOf("red" to 1)); awaitCancellation() } }))
        pond.setCancellingGracePeriod(5.seconds)
        val job = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()

        job.cancel()
        advanceTimeBy(4.seconds)
        assertEquals(1, pond.store.get(Route("doc", "red")))
        advanceTimeBy(2.seconds)
        assertNull(pond.store.get())
    }

    @Test
    fun `a document that ends leaves the store once those it ended have its last value`() = runTest {
        val pond = pond(Docs(gush = { flowOf(mapOf("red" to 1, "blue" to 2)) }))
        val red = mutableListOf<Any?>()
        val blue = mutableListOf<Any?>()
        launch { pond.stream(Route("doc", "red")).collect { red += it } }
        launch { pond.stream(Route("doc", "blue")).collect { blue += it } }
        advanceUntilIdle()

        assertEquals(listOf<Any?>(1), red)
        assertEquals(listOf<Any?>(2), blue)
        assertNull(pond.store.get())
    }

    @Test
    fun `a document taken over by another is not removed with the one that had it`() = runTest {
        val mapping = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val flows = mapOf("A" to MutableSharedFlow<Any?>(replay = 1), "B" to MutableSharedFlow(replay = 1))
        val pond = pond(Docs({ mapping }, { flows.getValue(it) }))
        val seen = mutableListOf<Any?>()
        val job = launch { pond.stream(Route("doc", "v"), BufferingPolicy.Unbounded).collect { seen += it } }
        flows.getValue("A").emit(mapOf("v" to "A"))
        flows.getValue("B").emit(mapOf("v" to "B"))

        mapping.emit("A" to Route("doc")); advanceUntilIdle()
        mapping.emit("B" to Route("doc")); advanceUntilIdle()

        assertNull(pond.referenceCount("A"))
        assertEquals(listOf<Any?>("A", "B"), seen)
        assertEquals("B", pond.store.get(Route("doc", "v")))
        job.cancel()
    }

    @Test
    fun `a document that took over a route and never got a value leaves nothing of the one before it`() = runTest {
        val mapping = MutableSharedFlow<Pair<String, Route>?>(replay = 1)
        val pond = pond(Docs({ mapping }, { if (it == "A") flow { emit(mapOf("v" to "A")); awaitCancellation() } else flow { awaitCancellation() } }))
        val job = launch { pond.stream(Route("doc", "v")).collect {} }
        mapping.emit("A" to Route("doc")); advanceUntilIdle()
        mapping.emit("B" to Route("doc")); advanceUntilIdle()
        assertEquals("A", pond.store.get(Route("doc", "v"))) // until the new document has a value, the old one's

        job.cancel(); advanceUntilIdle()

        assertNull(pond.referenceCount("B"))
        assertNull(pond.store.get())
    }

    @Test
    fun `a document that never gets a value leaves nothing where it was to write`() = runTest {
        var streams = 0
        val pond = pond(Docs(gush = { flow { if (++streams == 1) emit(mapOf("red" to 1)); awaitCancellation() } }))
        val first = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()
        first.cancel(); advanceUntilIdle()
        assertNull(pond.store.get())

        pond.store.set(Route("doc", "red"), "left behind")
        val second = launch { pond.stream(Route("doc", "red")).collect {} }
        advanceUntilIdle()
        second.cancel(); advanceUntilIdle()

        assertNull(pond.store.get())
    }

    @Test
    fun `removing a released document keeps one still streamed below it`() = runTest {
        val pond = pond(Docs(
            mapping = { if (it.size >= 2 && it.elementAt(1) == Location("b")) flowOf("B" to it.take(2)) else flowOf("A" to it.take(1)) },
            gush = { id -> flow { emit(if (id == "A") mapOf("x" to 1) else mapOf("y" to 2)); awaitCancellation() } },
        ))
        val seen = mutableListOf<Any?>()
        val above = launch { pond.stream(Route("a", "x")).collect {} }
        advanceUntilIdle()
        val below = launch { pond.stream(Route("a", "b", "y"), BufferingPolicy.Unbounded).collect { seen += it } }
        advanceUntilIdle()
        assertEquals<Any?>(mapOf("a" to mapOf("x" to 1, "b" to mapOf("y" to 2))), pond.store.get())

        above.cancel(); advanceUntilIdle()

        assertEquals<Any?>(mapOf("a" to mapOf("b" to mapOf("y" to 2))), pond.store.get())
        assertEquals(listOf<Any?>(2), seen)
        below.cancel(); advanceUntilIdle()
        assertNull(pond.store.get())
    }
}
