package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The examples in README.md, kept compiling and true. */
internal class ReadmeTest {

    @Test
    fun values() {
        val o = any()

        o["one"] = 1
        o["one", 2] = 2
        assertEquals(listOf(null, null, 2), o["one"])

        o["one", 2] = mapOf("three" to 4)
        assertEquals(4, o["one", 2, "three"])

        o["one", 2] = null
        assertNull(o())
    }

    @Test
    fun store() = runTest {
        val store = Store(StandardTestDispatcher(testScheduler))
        val heart = Route("way", "to", "my", "heart")

        store.set(heart, "?")

        val hearts = store.stream(heart)
            .onEach { if (it == "?") store.set(heart, "❤️") }
            .take(2)
            .toList()
        assertEquals(listOf("?", "❤️"), hearts)

        val updates = mutableListOf<Any?>()
        val job = launch { store.stream(heart).collect { updates += it } }
        advanceUntilIdle()
        store.set(Route("way", "to"), mapOf("my" to mapOf("heart" to "💛")))
        advanceUntilIdle()
        assertEquals(listOf<Any?>("❤️", "💛"), updates)
        job.cancel()
    }

    @Test
    fun transaction() = runTest {
        val store = Store(StandardTestDispatcher(testScheduler))

        val xs = mutableListOf<Any?>()
        val job = launch { store.stream(Route("x"), BufferingPolicy.Unbounded).collect { xs += it } }
        advanceUntilIdle()

        store.transaction {
            set(Route("x"), 1)
            set(Route("y"), 2)
            set(Route("x"), 3)
        }
        advanceUntilIdle()

        assertEquals(listOf<Any?>(null, 3), xs)
        assertEquals(mapOf("x" to 3, "y" to 2), store.get())
        job.cancel()
    }

    private class Documents(dispatcher: CoroutineDispatcher) : Geyser<String> {
        val store = Store(dispatcher)

        override fun stream(gush: String): Flow<Any?> = flow { emitAll(store.stream(Route(gush))) }

        override fun source(route: Route): Flow<Pair<String, Route>?> =
            flowOf(if (route.size < 2) null else route.take(2).joinToString("/") to route.take(2))
    }

    @Test
    fun pond() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val documents = Documents(dispatcher)
        documents.store.set(Route("users/42"), mapOf("name" to "Ada"))
        val pond = Pond(documents, dispatcher)

        val names = mutableListOf<Any?>()
        val job = launch {
            pond.stream(Route("users", "42", "name"))
                .catch { names += it }
                .collect { names += it }
        }
        advanceUntilIdle()

        assertEquals(listOf<Any?>("Ada"), names)
        job.cancel()
    }
}
