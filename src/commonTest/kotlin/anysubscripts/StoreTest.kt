package anysubscripts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import utils.RandomRoutes
import utils.not
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

internal class StoreTest {

    /** A store whose every interleaving is decided by the test scheduler. */
    private fun TestScope.store() = Store(StandardTestDispatcher(testScheduler))

    @Test
    fun stream() = runTest {
        val store = store()
        val route = !listOf("way", "to", "my", "heart")

        store.set(route, "?")

        val hearts = store.stream(route)
            .onEach {
                when (it) {
                    "?" -> store.set(route, "❤️")
                    "❤️" -> store.set(route, "💛")
                    "💛" -> store.set(route, "💚")
                    "💚" -> {}
                    else -> fail("What else is in there? $it")
                }
            }
            .transformWhile { emit(it); it != "💚" }
            .toList()

        assertEquals(listOf("?", "❤️", "💛", "💚"), hearts)
    }

    @Test
    fun `update upstream`() = runTest {
        val store = store()
        val route = !listOf("a", 2, "c")
        val parent = !listOf("a", 2)

        store.set(route, "?")

        val hearts = store.stream(route)
            .onEach {
                when (it) {
                    "?" -> store.set(parent, mutableMapOf("c" to "❤️"))
                    "❤️" -> store.set(parent, mutableMapOf("c" to "💛"))
                    "💛" -> store.set(parent, mutableMapOf("c" to "💚"))
                    "💚" -> {}
                    else -> fail("What else is in there? $it")
                }
            }
            .transformWhile { emit(it); it != "💚" }
            .toList()

        assertEquals(listOf("?", "❤️", "💛", "💚"), hearts)
    }

    @Test
    fun `update downstream`() = runTest {
        val store = store()
        val route = !listOf("a", 2, "c")
        val parent = !listOf("a", 2)

        store.set(route, "?")

        val hearts = store.stream(parent)
            .map { it["c"] }
            .onEach {
                when (it) {
                    "?" -> store.set(route, "❤️")
                    "❤️" -> store.set(route, "💛")
                    "💛" -> store.set(route, "💚")
                    "💚" -> {}
                    else -> fail("What else is in there? $it")
                }
            }
            .transformWhile { emit(it); it != "💚" }
            .toList()

        assertEquals(listOf("?", "❤️", "💛", "💚"), hearts)
    }

    @Test
    fun batch() = runTest {
        val routes = RandomRoutes(
            keys = "abc".map { it.toString() },
            indices = listOf(1, 2),
            keyBias = 0.8f,
            length = 3..12,
            seed = 4
        ).generate(10000)

        val o = store()
        val o2 = store()
        val route = !listOf("b", "b")

        var countO = 0
        var countO2 = 0
        var result: Any? = null

        var lastO: Any? = null
        launch { o.stream(route, BufferingPolicy.Unbounded).collect { countO += 1; lastO = it } }
        launch {
            o2.stream(route, BufferingPolicy.Unbounded).collect {
                countO2 += 1
                result = it
            }
        }
        advanceUntilIdle()

        val updates: BatchUpdates = routes.map {
            o.set(it, "✅")
            it to "✅"
        }.toMutableList()

        o2.batch(updates)
        advanceUntilIdle()

        assertEquals(o.get(), o2.get())
        assertEquals(o.get(route), result)

        assertEquals(2, countO2) // initial nil, followed by the batch update
        // Not batched: initial nil, each of the 723 sets under b.b, and the 562 that wipe it by turning b into a list or
        // back, which Swift doesn't tell it of.
        assertEquals(1286, countO)
        assertEquals(o.get(route), lastO)
        coroutineContext.cancelChildren()
    }

    @Test
    fun transactions() = runTest {
        val o = store()
        val routeToX = listOf(!"x")
        val routeToY = listOf(!"y")
        val routeToZ = listOf(!"z")

        val xs = mutableListOf<Any?>()
        launch { o.stream(routeToX, BufferingPolicy.Unbounded).collect { xs += it } }
        advanceUntilIdle()

        o.transaction {
            set(routeToX, 1)
            set(routeToY, 1)

            transaction {
                set(routeToX, 2)
                set(routeToY, 2)

                try {
                    transaction {
                        set(routeToZ, 3)
                        throw IllegalStateException("Someones feelings have to get hurt")
                    }
                } catch (exception: IllegalStateException) {
                }
                transaction {
                    set(routeToX, 3)
                    set(routeToY, 3)
                }
            }
        }
        advanceUntilIdle()

        assertEquals(listOf<Any?>(null, 3), xs)
        assertEquals(mapOf("x" to 3, "y" to 3), o.get())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `transaction level`() = runTest {
        val o = store()
        o.transaction {
            assertEquals(1, transactionalLevel())

            transaction {
                assertEquals(2, transactionalLevel())

                try {
                    transaction {
                        assertEquals(3, transactionalLevel())
                        throw IllegalStateException("Someones feelings have to get hurt")
                    }
                } catch (exception: Exception) {
                }

                transaction {
                    assertEquals(3, transactionalLevel())
                }
            }
        }
        assertEquals(0, o.transactionalLevel())
    }

    @Test
    fun `10 000 subscriptions`() = runTest {
        val routes = RandomRoutes(
            keys = "abcde".map { it.toString() },
            indices = listOf(1, 2, 3),
            keyBias = 0.8f,
            length = 5..20,
            seed = 4
        ).generate(10_000)

        val o = store()
        val o2 = store()

        routes.forEach { route ->
            launch {
                o.stream(route, BufferingPolicy.Unbounded)
                    .filterIsInstance<String>()
                    .collect { o2.set(route, it) }
            }
        }
        advanceUntilIdle()

        routes.forEach { route -> o.set(route, "✅") }
        advanceUntilIdle()

        assertEquals(o.get(), o2.get())
        coroutineContext.cancelChildren()
    }

    /** Deliberately on real threads: two writers race, and every round must still agree. */
    @Test
    fun `thread safety`() = runTest {
        val f: (String) -> List<Route> = { alphabet ->
            RandomRoutes(
                keys = alphabet.map { it.toString() },
                indices = listOf(),
                keyBias = 1f,
                length = 2..7,
                seed = 7
            ).generate(1000)
        }

        val high = f("AB")
        val low = f("ab")

        val o = Store(Dispatchers.Default)
        val results = mutableListOf<Any?>()

        repeat(10) {
            listOf(high, low)
                .map { routes -> launch(Dispatchers.Default) { routes.forEach { o.set(it, "✅") } } }
                .joinAll()
            results += o.get()
        }

        assertTrue(results.drop(1).all { it == results.first() })
    }
}
