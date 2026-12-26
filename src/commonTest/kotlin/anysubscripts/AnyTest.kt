package anysubscripts

import kotlin.test.Test
import utils.RandomRoutes
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.measureTime

@OptIn(ExperimentalTime::class)
class AnyTest {

    @Test
    fun subscripts() {
        val o = any()

        o.value = null
        o.value = emptyList<Any?>()
        o.value = emptyMap<String, Any?>()

        o[emptyList<Location>()] = "👋"
        assertEquals("👋", o())

        o["one"] = 1
        assertEquals(1, o["one"])

        o["one", 2] = 2
        assertEquals(2, o["one", 2])

        o["one", 3] = null
        assertEquals(listOf(null, null, 2), o["one"]) // did not append

        o["one", 2] = mapOf("three" to 4)
        assertEquals(4, o["one", 2, "three"])

        o["one", 2] = null
        assertNull(o["one"])

        o["one", "two"] = null
        assertNull(o())
    }

    @Test
    fun `missing route reads as null`() {
        val o = any()
        o["a", "b"] = 1

        assertNull(o["x", "a"]) // must not restart from the root at "a"
        assertNull(o["a", 0, "b"])
    }

    @Test
    fun `conflicting container is replaced`() {
        val o = any()
        o[1, "d"] = "map"
        o[1, 2] = "list"

        assertEquals("list", o[1, 2])
        assertNull(o[1, "d"])
    }

    @Test
    fun `get set validity`() {
        val randomRoutes =
            RandomRoutes(
                keys = "abcde".map { it.toString() },
                indices = listOf(1, 2, 3),
                keyBias = 0.8f,
                length = 5..20,
                seed = 4
            )

        val routes = randomRoutes.generate(10000)

        val o = any()

        routes.forEach { route ->
            o[route] = "✅"
            assertEquals("✅", o[route])
        }
    }

    @Test
    fun `get performance`() {
        val routes = RandomRoutes(
            keys = "abcde".map { it.toString() },
            indices = listOf(1, 2, 3),
            keyBias = 0.8f,
            length = 5..20,
            seed = 4
        ).generate(10000)

        val o = any()
        routes.forEach { route -> o[route] = "✅" }

        var p: Any? = null
        measureTime {
            routes.forEach { route -> p = o[route] }
        }.also {
            println(it)
        }

        assertEquals("✅", p)
    }

    @Test
    fun `set performance`() {
        val randomRoutes =
            RandomRoutes(
                keys = "abcde".map { it.toString() },
                indices = listOf(1, 2, 3),
                keyBias = 0.8f,
                length = 5..20,
                seed = 4
            )

        val routes = randomRoutes.generate(10000)

        val o = any()

        measureTime {
            routes.forEach { route ->
                o[route] = "✅"
            }
        }.also {
            println(it)
        }
    }

    @Test
    fun `a write costs the same however much its containers hold`() {
        fun fill(count: Int): Duration = (1..3).minOf {
            val o = any()
            measureTime {
                repeat(count) { o["map", "key $it"] = it }
                repeat(count) { o["list", it] = it }
            }.also {
                assertEquals(count, (o["map"] as Map<*, *>).size)
                assertEquals(count, (o["list"] as List<*>).size)
            }
        }

        // Eight times the writes take about eight times as long; copying each container on every write, sixty-four.
        val small = fill(5_000)
        val large = fill(40_000)
        assertTrue(large < small * 30, "5,000 writes took $small, 40,000 took $large")
    }

    @Test
    fun `frozen values equal and print as the maps and lists they came from`() {
        val map = mapOf("a" to listOf(1, null, mapOf("b" to 2)), "c" to 3)
        val o = any(map)

        assertEquals<Any?>(map, o())
        assertEquals(o(), map)
        assertEquals(map.hashCode(), o().hashCode())
        assertEquals(map.toString(), o().toString())
        assertEquals(listOf("a", "c"), (o() as Map<*, *>).keys.toList())

        o["d"] = 4
        o["a", 1] = "x"
        assertEquals<Any?>(mapOf("a" to listOf(1, "x", mapOf("b" to 2)), "c" to 3, "d" to 4), o())
        assertEquals(any(o()), o)
    }
}
