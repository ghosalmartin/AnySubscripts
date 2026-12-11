package anysubscripts.lexicon

import anysubscripts.BufferingPolicy
import anysubscripts.Location
import anysubscripts.Pond
import anysubscripts.Route
import anysubscripts.Store
import anysubscripts.get
import kotlinx.coroutines.flow.Flow
import lexicon.I
import lexicon.K

/**
 * Where [this] tag lives in a store: a key for each name, followed by the tag's index, if it has
 * one, as a key too. `app.document[42].editor` is `["app", "document", "42", "editor"]`.
 *
 * Indices are always keys, as they print the same in the tag's id whatever their type, and so that
 * a numeric id never makes a list.
 */
public val I.route: Route
    get() {
        val indices = (this as? K<*>)?.`____`?.mapKeys { it.key.`__` }.orEmpty()
        val tag = (this as? K<*>)?.`___`?.`__` ?: `__`
        val route = mutableListOf<Location>()
        var id = ""
        for (name in tag.split('.')) {
            id = if (id.isEmpty()) name else "$id.$name"
            route += Location(name)
            indices[id]?.let { route += Location(it.toString()) }
        }
        return route
    }

public suspend fun Store.stream(tag: I, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
    stream(tag.route, bufferingPolicy)

public suspend fun Store.set(tag: I, value: Any?): Unit = set(tag.route, value)

public suspend fun Store.get(tag: I): Any? = get(tag.route)

public fun Pond<*>.stream(tag: I, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
    stream(tag.route, bufferingPolicy)

/** The value at [tag] inside [this]. */
public operator fun Any?.get(tag: I): Any? = this[tag.route]
