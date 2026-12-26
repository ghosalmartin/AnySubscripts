package anysubscripts

import kotlin.test.Test
import utils.RandomRoutes
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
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
    fun `a write shares what it does not change and gives back the same value when it changes nothing`() {
        val o = any(mapOf("map" to mapOf("a" to 1, "b" to mapOf("c" to 2)), "list" to listOf(1, mapOf("d" to 3))))
        val before = o()

        o["map", "a"] = 1
        o["map", "b"] = mapOf("c" to 2)
        o["map", "x"] = null
        o["list", 1, "d"] = 3
        o["list", 9] = null
        o[Route()] = mapOf("map" to mapOf("a" to 1, "b" to mapOf("c" to 2)), "list" to listOf(1, mapOf("d" to 3)))
        assertSame(before, o())

        o["map", "a"] = 5
        assertNotSame(before, o())
        assertSame(before["list"], o["list"])
        assertSame(before["map", "b"], o["map", "b"])
    }

    @Test
    fun `writing a map with its keys in another order takes the new order`() {
        val o = any(mapOf("doc" to mapOf("a" to 1, "b" to mapOf("c" to 2, "d" to 3))))

        o["doc"] = mapOf("b" to mapOf("c" to 2, "d" to 3), "a" to 1)
        assertEquals(listOf("b", "a"), (o["doc"] as Map<*, *>).keys.toList())

        o["doc"] = mapOf("b" to mapOf("d" to 3, "c" to 2), "a" to 1)
        assertEquals(listOf("d", "c"), (o["doc", "b"] as Map<*, *>).keys.toList())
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

    @Test
    fun `setting never gives back or keeps the map or list it was given`() {
        val list = mutableListOf(1)
        val map = mutableMapOf<String, Any?>("a" to list)

        val same = map.setting(Route("a"), listOf(1)) as Map<*, *>
        val skipped = list.setting(Route(-1), 5) as List<*>
        val whole = map.setting(Route(), mapOf("a" to listOf(1)))
        list += 2
        map["b"] = 3

        assertEquals<Any?>(mapOf("a" to listOf(1)), same)
        assertEquals<Any?>(listOf(1), skipped)
        assertEquals<Any?>(mapOf("a" to listOf(1)), whole)
    }
}
