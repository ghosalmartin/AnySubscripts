package anysubscripts

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

internal class DictionaryStoreTest {

    private fun <Key, Value> TestScope.store(dictionary: Map<Key, Value> = emptyMap()) =
        DictionaryStore(dictionary, StandardTestDispatcher(testScheduler))

    @Test
    fun stream() = runTest {
        val o = store(mapOf("heart" to "?"))

        val hearts = o.stream("heart")
            .onEach { heart ->
                when (heart) {
                    "?" -> o.set("heart", "❤️")
                    "❤️" -> o.set("heart", "💛")
                    "💛" -> {
                        o.set("fart", "😱")
                        o.set("heart", "💚")
                    }
                    "💚" -> {}
                    else -> fail("Unexpected: '$heart'")
                }
            }
            .transformWhile { emit(it); it != "💚" }
            .toList()

        assertEquals(listOf("?", "❤️", "💛", "💚"), hearts)
        assertEquals("💚", o.get("heart"))
        assertEquals("😱", o.get("fart"))
        assertEquals(2, o.dictionary().size)
    }

    @Test
    fun `stream from empty`() = runTest {
        val o = store<String, String>()

        val hearts = o.stream("heart")
            .onEach { heart ->
                when (heart) {
                    null -> o.set("heart", "❤️")
                    "❤️" -> o.set("heart", "💛")
                    "💛" -> {
                        o.set("fart", "😱")
                        o.set("heart", "💚")
                    }
                    "💚" -> {}
                    else -> fail("Unexpected: '$heart'")
                }
            }
            .transformWhile { emit(it); it != "💚" }
            .toList()

        assertEquals(listOf(null, "❤️", "💛", "💚"), hearts)
        assertEquals(mapOf("heart" to "💚", "fart" to "😱"), o.dictionary())
    }

    @Test
    fun batch() = runTest {
        val o = store<String, Int>()

        val xs = mutableListOf<Int?>()
        launch { o.stream("x", BufferingPolicy.Unbounded).collect { xs += it } }
        advanceUntilIdle()

        val batch = DictionaryStore.BatchUpdates<String, Int>()
        batch.set("x", 1)
        batch.set("y", 1)
        batch.set("x", 2)
        batch.set("y", 2)
        batch.set("x", 3)
        batch.set("y", 3)

        assertEquals(3, batch.get("x"))

        o.batch(batch)
        advanceUntilIdle()

        assertEquals(listOf(null, 3), xs)
        assertEquals(mapOf("x" to 3, "y" to 3), o.dictionary())
        coroutineContext.cancelChildren()
    }

    @Test
    fun transaction() = runTest {
        val o = store<String, Int>()

        val xs = mutableListOf<Int?>()
        launch { o.stream("x", BufferingPolicy.Unbounded).collect { xs += it } }
        advanceUntilIdle()

        o.transaction {
            o.set("x", 1)
            o.set("y", 1)

            o.transaction {
                o.set("x", 2)
                o.set("y", 2)

                try {
                    o.transaction {
                        o.set("z", 3)
                        throw DictionaryStore.Error.NilAt("x")
                    }
                } catch (_: DictionaryStore.Error) {
                }

                o.transaction {
                    o.set("x", 3)
                    o.set("y", 3)
                }
            }
        }
        advanceUntilIdle()

        assertEquals(listOf(null, 3), xs)
        assertEquals(mapOf("x" to 3, "y" to 3), o.dictionary())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `transaction level`() = runTest {
        val o = store<String, Int>()

        o.transaction {
            assertEquals(1, o.transactionLevel())

            o.transaction {
                assertEquals(2, o.transactionLevel())

                try {
                    o.transaction {
                        assertEquals(3, o.transactionLevel())
                        throw DictionaryStore.Error.NilAt("x")
                    }
                } catch (_: DictionaryStore.Error) {
                }

                o.transaction {
                    assertEquals(3, o.transactionLevel())
                }
            }
        }
        assertEquals(0, o.transactionLevel())
    }

    @Test
    fun get() = runTest {
        val o = store<String, Any>(mapOf("one" to 1))

        assertEquals(1, o.getAs<String, Int>("one"))
        assertFailsWith<DictionaryStore.Error.NilAt> { o.get("two") }
        assertFailsWith<DictionaryStore.Error.Casting> { o.getAs<String, String>("one") }
    }
}
