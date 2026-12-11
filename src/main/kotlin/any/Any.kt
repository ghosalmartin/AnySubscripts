package any

import Location
import Route
import dropFirst
import kotlin.reflect.KProperty

val Any?.recursivelyFlatMapped get(): Any? = (this as any).invoke()?.let { Any(it) }
fun Any(Any: Any) = Any.recursivelyFlatMapped ?: Any

private val Any?.delegate: Any? get() = (this as? any)?.delegate()
private val Any?.delegateOrValue: Any? get() = delegate ?: this

fun <T> Any?.cast(): T =
    (recursivelyFlatMapped as? T) ?: throw ClassCastException("Casting $recursivelyFlatMapped failed")

data class any(private var internal: Any? = null) {
    override fun toString(): String = internal.toString()
    operator fun getValue(thisRef: Any?, property: KProperty<*>): any = this
    operator fun setValue(thisRef: Any?, property: KProperty<*>?, value: Any?) {
        internal = when (value) {
            null -> null
            is any -> value
            else -> {
                any().apply { internal = value }
            }
        }
    }

    internal fun delegate(): Any? = (internal as? any)?.delegate ?: internal

    fun invoke(): Any? = (internal as? any)()?.run {
        when (this) {
            is List<*> -> map { it() }
            is Map<*, *> -> toMap().mapValues { it.value() }
            else -> this
        }
    } ?: internal

    internal fun snapshot(): any = any(internal.snapshot())
}

/**
 * A deep copy that shares no mutable maps or lists with the receiver, so a value handed out of a
 * `Store` cannot change, or be read mid-change, when the store is written to afterwards.
 */
internal fun Any?.snapshot(): Any? =
    when (this) {
        is any -> snapshot()
        is Map<*, *> -> entries.associateTo(LinkedHashMap()) { (key, value) -> key to value.snapshot() }
        is List<*> -> mapTo(ArrayList(size)) { it.snapshot() }
        else -> this
    }

operator fun Any?.invoke(): Any? = (this as? any)?.invoke()
fun Any?.setThis(any: Any?): Any? = apply { (this as? any)?.setValue(this, null, any) }

operator fun Any?.set(vararg any: Any, newValue: Any?) =
    set(
        route = any.toList().map {
            when (it) {
                is String -> Location(it)
                is Int -> Location(it)
                else -> throw IllegalArgumentException("Only strings and ints are supported as keys")
            }
        },
        newValue = newValue
    )

operator fun Any?.get(vararg any: Any) =
    get(
        route = any.toList().map {
            when (it) {
                is String -> Location(it)
                is Int -> Location(it)
                else -> throw IllegalArgumentException("Only strings and ints are supported as keys")
            }
        }
    )

operator fun Any?.get(vararg route: Location): Any? = get(route = route.toList())
operator fun Any?.set(vararg route: Location, newValue: Any?) =
    set(route = route.toList(), newValue = newValue)

operator fun Any?.get(route: Route): Any? =
    accumulateRoute(route) { item, location ->
        item[location]
    }

/**
 * The child at the first location is updated as a value and then written back, so a key replaces
 * a list with a map (and an index a map with a list), and a container left empty is removed all
 * the way up.
 */
operator fun Any?.set(route: Route, newValue: Any?) {
    if (route.isEmpty()) {
        setThis(newValue)
        return
    }
    val first = route.first()
    val rest = route.dropFirst
    if (rest.isEmpty()) {
        this[first] = newValue
        return
    }
    val child = any().apply { setThis(this@set[first]) }
    child[rest] = newValue
    this[first] = child.delegate
}

operator fun Any?.get(fork: Location): Any? =
    when (fork) {
        is Location.Key -> this[fork.key]
        is Location.Index -> this[fork.index]
    }

operator fun Any?.set(fork: Location, newValue: Any?) =
    when (fork) {
        is Location.Key -> this[fork.key] = newValue
        is Location.Index -> this[fork.index] = newValue
    }

operator fun Any?.get(key: String): Any? =
    (delegateOrValue as? Map<String, Any>)?.get(key).run { delegateOrValue }

operator fun Any?.set(key: String, newValue: Any?) {
    val map = (delegate as? MutableMap<String, Any>) ?: mutableMapOf()
    val delegate = newValue.anyOrNull

    if (delegate != null) {
        map.put(key, delegate)
    } else {
        map.remove(key)
    }

    setThis(if (map.isEmpty()) null else map)
}

operator fun Any?.get(index: Int): Any? =
    (delegateOrValue as? Collection<Any>)?.elementAtOrNull(index)?.run { delegateOrValue }

operator fun Any?.set(index: Int, newValue: Any?) {
    val collection = (this() as? MutableList<Any?>) ?: mutableListOf()

    repeat(maxOf(0, index - collection.size + 1)) {
        collection.add(null)
    }
    collection[index] = newValue.anyOrNull

    if (collection[index] == null) {
        val i: Int = collection.dropLast(1).indexOfLast { it != null } + 1
        if (i <= 0) {
            setThis(null)
            return
        }

        setThis(collection.subList(0, i))
    } else {
        setThis(collection)
    }
}

private fun Any?.accumulateRoute(route: Route, get: (Any?, Location) -> Any?) =
    route.fold(if (this is any) delegate else this) { accumulator, location -> get(accumulator, location) }

private val Any?.anyOrNull: Any?
    get() =
        this?.run {
            any().apply {
                setValue(this, null, this@run)
            }
        }
