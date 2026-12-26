package anysubscripts

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

/*
 * Values are immutable trees of `Map<String, Any?>`, `List<Any?>` and scalars. A write returns a new
 * tree that copies only a path through the containers along its route and shares everything else, so
 * a value can be handed out, kept and compared without ever being copied again, and a write costs
 * the same however much its containers hold.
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
 *
 * A write that changes nothing gives back the very value it was made on, when that is a frozen one or a scalar, so
 * whether anything changed is one identity check; a map or list that is not frozen is never given back, nor kept. Putting a map's keys in another order is a change.
 */
public fun Any?.setting(route: Route, value: Any?): Any? = setting(route.toList(), 0, value.frozen())

private fun Any?.setting(route: List<Location>, from: Int, value: Any?): Any? {
    if (from == route.size) return if (isSameAs(value)) this else value
    val location = route[from]
    return setting(location, this[location].setting(route, from + 1, value))
}

private fun Any?.setting(location: Location, value: Any?): Any? =
    when (location) {
        is Location.Key -> {
            val map = when (this) {
                is FrozenMap -> map
                is Map<*, *> -> persistentMapOf<String, Any?>().puttingAll(stringKeyed())
                else -> persistentMapOf()
            }
            when {
                this is FrozenMap && map[location.key] === value -> this // the same value, or already not there
                else -> {
                    val set = if (value == null) map.removing(location.key) else map.putting(location.key, value)
                    if (set.isEmpty()) null else FrozenMap(set)
                }
            }
        }
        is Location.Index -> {
            val index = location.index
            if (index < 0) {
                frozen()
            } else {
                val original = when (this) {
                    is FrozenList -> list
                    is List<*> -> persistentListOf<Any?>().addingAll(this)
                    else -> persistentListOf()
                }
                var list = original
                if (index < list.size) {
                    if (list[index] !== value) list = list.replacingAt(index, value)
                } else if (value != null) {
                    list = list.mutate { while (it.size < index) it.add(null); it.add(value) }
                }
                while (list.isNotEmpty() && list.last() == null) list = list.removingAt(list.lastIndex)
                when {
                    list.isEmpty() -> null
                    this is FrozenList && list === original -> this
                    else -> FrozenList(list)
                }
            }
        }
    }

/**
 * Whether [value] is this value over again: equal to it, with the keys of every map in it in the same order. Maps
 * that only equal each other can still be told apart by that order, so one is not a stand-in for the other.
 */
internal fun Any?.isSameAs(value: Any?): Boolean =
    when {
        this === value -> true
        this is FrozenMap -> value is FrozenMap && (map === value.map || size == value.size && isSameAs(value))
        this is FrozenList -> value is FrozenList && (list === value.list || size == value.size && indices.all { this[it].isSameAs(value[it]) })
        // A container that is not frozen is its owner's to change, so it is never taken for the value itself.
        this is Map<*, *> || this is List<*> -> false
        else -> this == value
    }

private fun FrozenMap.isSameAs(value: FrozenMap): Boolean {
    val others = value.entries.iterator()
    return entries.all { (key, mine) -> others.next().let { key == it.key && mine.isSameAs(it.value) } }
}

/**
 * An immutable deep copy of [this], made once when a value enters a tree. Values that are already
 * frozen are returned as they are, so moving them between trees costs nothing.
 */
public fun Any?.frozen(): Any? =
    when (this) {
        is FrozenMap, is FrozenList -> this
        is any -> value
        is Map<*, *> -> FrozenMap(persistentMapOf<String, Any?>().mutate { map -> forEach { (key, value) -> map[key.toString()] = value.frozen() } })
        is List<*> -> FrozenList(persistentListOf<Any?>().mutate { list -> forEach { list.add(it.frozen()) } })
        else -> this
    }

private class FrozenMap(val map: PersistentMap<String, Any?>) : Map<String, Any?> by map {
    override fun equals(other: Any?): Boolean = this === other || map == ((other as? FrozenMap)?.map ?: other)
    override fun hashCode(): Int = map.hashCode()
    override fun toString(): String = map.toString()
}

private class FrozenList(val list: PersistentList<Any?>) : List<Any?> by list {
    override fun equals(other: Any?): Boolean = this === other || list == ((other as? FrozenList)?.list ?: other)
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

private fun Array<out Any>.toRoute(): Route = Route(*this)
