package anysubscripts

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

internal class ValueStoreTest {

    @Test
    fun stream() = runTest {
        val o = ValueStore("❤️", StandardTestDispatcher(testScheduler))

        val hearts = mutableListOf<String>()
        launch { o.stream(BufferingPolicy.Unbounded).collect { hearts += it } }
        advanceUntilIdle()

        o.set("💛")
        o.set("💚")
        advanceUntilIdle()

        assertEquals(listOf("❤️", "💛", "💚"), hearts)
        coroutineContext.cancelChildren()
    }

    @Test
    fun inout() = runTest {
        val o = ValueStore(1, StandardTestDispatcher(testScheduler))

        o.inout { it + 1 }

        assertEquals(2, o.value())
    }
}
