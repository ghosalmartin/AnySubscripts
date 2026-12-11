package utils

import anysubscripts.Geyser
import anysubscripts.Location
import anysubscripts.Route
import anysubscripts.Store
import anysubscripts.description
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * A versioned document database: the first [gushRouteCount] locations of a route name a document,
 * stored in [store] under a single key such as `"v/1.0/way/to"`.
 */
class Database(dispatcher: CoroutineDispatcher = Dispatchers.Default) : Geyser<String> {

    val store = Store(dispatcher)

    private val version = MutableStateFlow("v/1.0/")
    private val gushRouteCount = 2

    fun setVersion(version: String) {
        this.version.value = version
    }

    /** Where [route] lives in [store] for the given [version]. */
    fun route(route: Route, version: Int): Route =
        listOf(Location("v/$version.0/${route.take(gushRouteCount).joinToString("/")}")) + route.drop(gushRouteCount)

    override fun stream(gush: String): Flow<Any?> = flow { emitAll(store.stream(Location(gush))) }

    override fun source(route: Route): Flow<Pair<String, Route>?> =
        if (route.size < gushRouteCount) {
            flowOf(null)
        } else {
            val subRoute = route.take(gushRouteCount)
            version.map { version -> version + subRoute.joinToString("/") { it.description } to subRoute }
        }
}
