package anysubscripts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.retry
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import utils.not
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class PondErrorTest {

    /** One document, `"doc"`, at the first location of every route, whose stream the test drives. */
    private class Documents(val gush: () -> Flow<Any?>, val mapping: Flow<Pair<String, Route>?>? = null) : Geyser<String> {
        var streams = 0

        override fun stream(gush: String): Flow<Any?> = gush().also { streams += 1 }

        override fun source(route: Route): Flow<Pair<String, Route>?> =
            mapping ?: flowOf("doc" to route.take(1))
    }

    @Test
    fun `gush failure fails its subscribers`() = runTest {
        val failure = CompletableDeferred<Unit>()
        val geyser = Documents(gush = {
            flow {
                emit(mapOf("red" to "❤️", "blue" to "💙"))
                failure.await()
                throw IllegalStateException("document gone")
            }
        })
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pond = Pond(geyser, dispatcher)

        val reds = mutableListOf<Any?>()
        val blues = mutableListOf<Any?>()
        val errors = mutableListOf<Throwable>()
        launch { pond.stream(!listOf("doc", "red")).catch { errors += it }.collect { reds += it } }
        launch { pond.stream(!listOf("doc", "blue")).catch { errors += it }.collect { blues += it } }
        advanceUntilIdle()

        assertEquals(listOf<Any?>("❤️"), reds)
        assertEquals(listOf<Any?>("💙"), blues)
        assertEquals(2, pond.referenceCount("doc"))

        failure.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("document gone", "document gone"), errors.map { it.message })
        assertNull(pond.referenceCount("doc"))
    }

    @Test
    fun `source failure fails the subscriber`() = runTest {
        val geyser = Documents(
            gush = { flowOf(mapOf("red" to "❤️")) },
            mapping = flow { throw IllegalStateException("no mapping") },
        )
        val pond = Pond(geyser, StandardTestDispatcher(testScheduler))

        val errors = mutableListOf<Throwable>()
        launch { pond.stream(!listOf("doc", "red")).catch { errors += it }.collect {} }
        advanceUntilIdle()

        assertEquals(listOf("no mapping"), errors.map { it.message })
    }

    @Test
    fun `retry resubscribes to a fresh gush`() = runTest {
        var attempts = 0
        val geyser = Documents(gush = {
            attempts += 1
            if (attempts == 1) flow { throw IllegalStateException("flaky") } else flow { emit(mapOf("red" to "❤️")); awaitCancellation() }
        })
        val pond = Pond(geyser, StandardTestDispatcher(testScheduler))

        val reds = mutableListOf<Any?>()
        val job = launch { pond.stream(!listOf("doc", "red")).retry(1).collect { reds += it } }
        advanceUntilIdle()

        assertEquals(listOf<Any?>("❤️"), reds)
        assertEquals(2, geyser.streams)
        assertTrue(job.isActive)
        job.cancel()
    }
}
