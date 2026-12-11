package anysubscripts

/*
 * Values are immutable trees of `Map<String, Any?>`, `List<Any?>` and scalars. A write returns a new
 * tree that copies only the containers along its route and shares everything else, so a value can
 * be handed out, kept and compared without ever being copied again.
 */

public operator fun Any?.get(route: Route): Any? =
    route.fold(this) { value, location -> value[location] }

public operator fun Any?.get(vararg route: Location): Any? = get(route.toList())

public operator fun Any?.get(vararg route: Any): Any? = get(route.toRoute())

@Suppress("UNCHECKED_CAST")
public operator fun Any?.get(location: Location): Any? =
    when (location) {
        is Location.Key -> (this as? Map<String, *>)?.get(location.key)
        is Location.Index -> (this as? List<*>)?.getOrNull(location.index)
    }

/**
 * This value with [value] at [route]. A key replaces anything that is not a map with one, and an
 * index anything that is not a list (padding it with nulls); a container left empty, and trailing
 * nulls in a list, are removed all the way up.
 */
public fun Any?.setting(route: Route, value: Any?): Any? = setting(route.toList(), 0, value.frozen())

private fun Any?.setting(route: List<Location>, from: Int, value: Any?): Any? {
    if (from == route.size) return value
    val location = route[from]
    return setting(location, this[location].setting(route, from + 1, value))
}

private fun Any?.setting(location: Location, value: Any?): Any? =
    when (location) {
        is Location.Key -> {
            val map = LinkedHashMap<String, Any?>((this as? Map<*, *>)?.stringKeyed() ?: emptyMap())
            if (value == null) map.remove(location.key) else map[location.key] = value
            if (map.isEmpty()) null else FrozenMap(map)
        }
        is Location.Index -> {
            val index = location.index
            if (index < 0) {
                this
            } else {
                val list = ArrayList<Any?>((this as? List<*>) ?: emptyList<Any?>())
                while (list.size <= index) list.add(null)
                list[index] = value
                while (list.isNotEmpty() && list.last() == null) list.removeAt(list.lastIndex)
                if (list.isEmpty()) null else FrozenList(list)
            }
        }
    }

/**
 * An immutable deep copy of [this], made once when a value enters a tree. Values that are already
 * frozen are returned as they are, so moving them between trees costs nothing.
 */
public fun Any?.frozen(): Any? =
    when (this) {
        is FrozenMap, is FrozenList -> this
        is any -> value
        is Map<*, *> -> FrozenMap(entries.associateTo(LinkedHashMap()) { (key, value) -> key.toString() to value.frozen() })
        is List<*> -> FrozenList(mapTo(ArrayList(size)) { it.frozen() })
        else -> this
    }

private class FrozenMap(private val map: Map<String, Any?>) : Map<String, Any?> by map {
    override fun equals(other: Any?): Boolean = map == other
    override fun hashCode(): Int = map.hashCode()
    override fun toString(): String = map.toString()
}

private class FrozenList(private val list: List<Any?>) : List<Any?> by list {
    override fun equals(other: Any?): Boolean = list == other
    override fun hashCode(): Int = list.hashCode()
    override fun toString(): String = list.toString()
}

@Suppress("UNCHECKED_CAST")
private fun Map<*, *>.stringKeyed(): Map<String, Any?> = this as Map<String, Any?>

/**
 * A mutable reference to an immutable value, for writing through routes in place:
 * `o["a", 1] = "✅"` is `o.value = o.value.setting(route, "✅")`.
 */
public class any(value: Any? = null) {

    public var value: Any? = value.frozen()
        set(newValue) {
            field = newValue.frozen()
        }

    public operator fun invoke(): Any? = value

    public operator fun get(route: Route): Any? = value[route]

    public operator fun get(vararg route: Any): Any? = value[route.toRoute()]

    public operator fun set(route: Route, newValue: Any?) {
        value = value.setting(route, newValue)
    }

    public operator fun set(vararg route: Any, newValue: Any?) {
        set(route.toRoute(), newValue)
    }

    override fun equals(other: Any?): Boolean = other is any && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value.toString()
}

private fun Array<out Any>.toRoute(): Route =
    map {
        when (it) {
            is String -> Location(it)
            is Int -> Location(it)
            is Location -> it
            else -> throw IllegalArgumentException("Only strings, ints and locations are supported in a route")
        }
    }
