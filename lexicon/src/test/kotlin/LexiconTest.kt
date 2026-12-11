import anysubscripts.Geyser
import anysubscripts.Location
import anysubscripts.Pond
import anysubscripts.Route
import anysubscripts.Store
import anysubscripts.lexicon.get
import anysubscripts.lexicon.route
import anysubscripts.lexicon.set
import anysubscripts.lexicon.stream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import lexicon.K
import lexicon.get
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** Uses `app.kt`, generated from `src/test/lexicon/app.taskpaper` by `lexicon-generate -t kotlin-lexicon`. */
class LexiconTest {

    @Test
    fun routes() {
        assertEquals(Route("app", "document", "editor"), app.document.editor.route)
        assertEquals(Route("app", "document", "42", "editor"), app.document[42].editor.route)
        assertEquals(Route("app", "document", "x9", "editor", "text"), app.document["x9"].editor.text.route)
        assertEquals(Route("app", "document", "1", "editor", "2"), app.document[1].editor[2].route)
        assertEquals(Route("app"), K(app).route)
    }

    @Test
    fun `numeric and string indices share a route`() {
        assertEquals(app.document["42"].title.route, app.document[42].title.route)
    }

    @Test
    fun values() {
        val value: Any = mapOf("app" to mapOf("document" to mapOf("42" to mapOf("title" to "Hello"))))
        assertEquals("Hello", value[app.document[42].title])
    }

    @Test
    fun store() = runTest {
        val store = Store(StandardTestDispatcher(testScheduler))
        val titles = mutableListOf<Any?>()
        launch { store.stream(app.document[42].title).take(3).toList(titles) }
        advanceUntilIdle()

        store.set(app.document[42].title, "Hello")
        advanceUntilIdle()
        store.set(app.document[7].title, "Not this one")
        store.set(app.document[42], mapOf("title" to "Bye"))
        advanceUntilIdle()

        assertEquals<List<Any?>>(listOf(null, "Hello", "Bye"), titles)
        assertEquals("Not this one", store.get(app.document[7].title))
        assertEquals(mapOf("title" to "Bye"), store.get(app.document[42]))
    }

    /** Each document, `app.document[id]`, is streamed whole from a backend. */
    private class Documents(val backend: MutableStateFlow<Map<String, Any?>>) : Geyser<String> {
        override fun stream(gush: String): Flow<Any?> = backend.map { it[gush] }
        override fun source(route: Route): Flow<Pair<String, Route>?> =
            flowOf((route.elementAtOrNull(2) as? Location.Key)?.let { it.key to route.take(3) })
    }

    @Test
    fun pond() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = MutableStateFlow<Map<String, Any?>>(mapOf("42" to mapOf("editor" to mapOf("text" to "Draft"))))
        val pond = Pond(Documents(backend), dispatcher)
        val texts = mutableListOf<Any?>()

        launch { pond.stream(app.document[42].editor.text).take(2).toList(texts) }
        advanceUntilIdle()
        backend.value = mapOf("42" to mapOf("editor" to mapOf("text" to "Final")))
        advanceUntilIdle()

        assertEquals<List<Any?>>(listOf("Draft", "Final"), texts)
    }

    @Test
    fun `interfaces type the tags`() {
        fun open(screen: K<lexicon.I>): String = screen.toString()
        val screens: List<lexicon.I> = listOf(app.screen.home, app.screen.settings)
        assertEquals(listOf(Route("app", "screen", "home"), Route("app", "screen", "settings")), screens.map { it.route })
        assertEquals("app.screen.home[1]", open(app.screen.home[1]))
    }
}
