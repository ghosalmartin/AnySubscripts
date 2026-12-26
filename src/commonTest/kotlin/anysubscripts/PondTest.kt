package anysubscripts

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import utils.Database
import utils.RandomRoutes
import utils.not
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

class PondTest {

    @Test
    fun versioning() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = Database(dispatcher)
        val pond = Pond(source = db, dispatcher = dispatcher)

        db.store.set(!listOf("v/2.0/way/to", "my", "heart"), "🤍")

        var hearts = ""

        launch {
            pond.stream(!listOf("way", "to", "my", "heart")).collect { heart ->
                heart as String?
                hearts += heart ?: ""
                when {
                    heart == null && hearts.isEmpty() -> db.store.set(!listOf("v/1.0/way/to", "my", "heart"), "❤️")
                    heart == "❤️" -> db.store.set(!listOf("v/1.0/way/to", "my", "heart"), "💛")
                    heart == "💛" -> db.store.set(!listOf("v/1.0/way/to", "my", "heart"), "💚")
                    heart == "💚" -> db.setVersion("v/2.0/")
                    heart == "🤍" -> {}
                    else -> fail("Unexpected: $heart")
                }
            }
        }
        advanceUntilIdle()

        assertEquals("❤️💛💚🤍", hearts)
        assertNull(pond.referenceCount("v/1.0/way/to"))
        assertEquals(1, pond.referenceCount("v/2.0/way/to"))
        coroutineContext.cancelChildren()
    }

    @Test
    fun `reference counting`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = Database(dispatcher)
        val pond = Pond(source = db, dispatcher = dispatcher)

        db.store.set(
            !"v/1.0/way/to",
            value = mapOf(
                "red" to mapOf("heart" to "❤️"),
                "blue" to mapOf("heart" to "💙")
            )
        )

        val reds = mutableListOf<Any?>()
        val blues = mutableListOf<Any?>()
        val red = launch { pond.stream(!listOf("way", "to", "red", "heart")).collect { reds += it } }
        val blue = launch { pond.stream(!listOf("way", "to", "blue", "heart")).collect { blues += it } }
        advanceUntilIdle()

        assertEquals(listOf<Any?>("❤️"), reds)
        assertEquals(listOf<Any?>("💙"), blues)
        assertEquals(2, pond.referenceCount("v/1.0/way/to"))

        red.cancel()
        advanceUntilIdle()
        assertEquals(1, pond.referenceCount("v/1.0/way/to"))

        blue.cancel()
        advanceUntilIdle()
        assertNull(pond.referenceCount("v/1.0/way/to"))
    }

    @Test
    fun `unmapped route ends the stream`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pond = Pond(source = Database(dispatcher), dispatcher = dispatcher)

        val values = mutableListOf<Any?>()
        val job = launch { pond.stream(!listOf("way")).collect { values += it } } // too short to name a document
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertEquals(emptyList(), values)
    }

    @Test
    fun `cancelling grace period`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = Database(dispatcher)
        val pond = Pond(source = db, dispatcher = dispatcher)
        val route = !listOf("way", "to", "my", "heart")

        pond.setCancellingGracePeriod(5.seconds)

        val first = launch { pond.stream(route).collect {} }
        advanceUntilIdle()
        first.cancel()
        advanceTimeBy(4.seconds)
        assertEquals(0, pond.referenceCount("v/1.0/way/to")) // unreferenced, but still in its grace period

        val second = launch { pond.stream(route).collect {} }
        advanceTimeBy(2.seconds) // past the first grace period's end
        assertEquals(1, pond.referenceCount("v/1.0/way/to")) // resubscribing kept it alive

        second.cancel()
        advanceUntilIdle()
        assertNull(pond.referenceCount("v/1.0/way/to"))
    }

    @Test
    fun `live mapping update`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = Database(dispatcher)
        val pond = Pond(source = db, dispatcher = dispatcher)

        val routes = RandomRoutes(
            keys = "abc".map { it.toString() },
            indices = listOf(),
            keyBias = 1f,
            length = 4..9,
            seed = 7
        ).generate(1000).distinct()

        for (version in 1..3) {
            routes.forEach { route -> db.store.set(db.route(route, version), "✅ v$version") }
        }

        val result = mutableMapOf<Route, String?>()
        routes.forEach { route ->
            launch { pond.stream(route).collect { result[route] = it as? String } }
        }
        advanceUntilIdle()

        routes.forEach { route ->
            val l = db.store.get(db.route(route, 1)) == "✅ v1"
            val r = db.store.get(db.route(route, 3)) == "✅ v3"
            assertEquals(l, r)
        }

        val v1 = result.toMap()
        assertEquals(routes.toSet(), v1.keys)
        assertTrue(v1.values.filterNotNull().isNotEmpty())
        assertTrue(v1.values.filterNotNull().all { it == "✅ v1" })

        result.clear()
        db.setVersion("v/3.0/")
        advanceUntilIdle()

        val v3 = result.toMap()
        // A route left with the value it had, which here is none, hears nothing.
        assertEquals(routes.filter { db.store.get(db.route(it, 1)) != db.store.get(db.route(it, 3)) }.toSet(), v3.keys)
        assertTrue(v3.size < routes.size)
        assertTrue(v3.values.filterNotNull().isNotEmpty())
        assertTrue(v3.values.filterNotNull().all { it == "✅ v3" })
        coroutineContext.cancelChildren()
    }
}
