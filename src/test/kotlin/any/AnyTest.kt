package any

import Location
import org.junit.jupiter.api.Test
import utils.RandomRoutes
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.ExperimentalTime
import kotlin.time.measureTime

@OptIn(ExperimentalTime::class)
class AnyTest {

    @Test
    fun subscripts() {
        var o: Any? by any()

        o = null
        o = emptyList<Any?>()
        o = emptyMap<Any?, Any?>()

        o[emptyList<Location>()] = "👋"
        assertEquals("👋", o[emptyList<Location>()])

        o["one"] = 1
        assertEquals(1, o["one"])

        o["one", 2] = 2
        assertEquals(2, o["one", 2])

        o["one", 3] = null
        assertEquals(listOf(null, null, 2), o["one"])

        o["one", 2] = mapOf("three" to 4)
        assertEquals(4, o["one", 2, "three"])

        o["one", 2] = null
        assertNull(o["one"])

        o["one", "two"] = null
        assertNull(o[emptyList<Location>()])
    }

    @Test
    fun `missing route reads as null`() {
        val o: Any? by any()
        o["a", "b"] = 1

        assertNull(o["x", "a"]) // must not restart from the root at "a"
        assertNull(o["a", 0, "b"])
    }

    @Test
    fun `conflicting container is replaced`() {
        val o: Any? by any()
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

        val o: Any? by any()

        routes.forEach { route ->
            o[route] = "✅"
            assertEquals("✅", o[route])
        }
    }

    @Test
    fun `path performance`() {
        val randomRoutes =
            RandomRoutes(
                keys = "abcde".map { it.toString() },
                indices = listOf(1, 2, 3),
                keyBias = 0.8f,
                length = 5..20,
                seed = 4
            )

        val routes = randomRoutes.generate(10000)

        measureTime {
            routes.forEach {
                get(it)
            }
        }.also {
            println(it)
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

        val o: Any? by any()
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

        val o: Any? by any()

        measureTime {
            routes.forEach { route ->
                o[route] = "✅"
            }
        }.also {
            println(it)
        }
    }
}
