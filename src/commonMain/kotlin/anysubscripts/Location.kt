package anysubscripts

public sealed interface Location : Comparable<Location> {
    public data class Index(val index: Int) : Location {
        override fun toString(): String = index.toString()
    }

    public data class Key(val key: String) : Location {
        override fun toString(): String = key
    }

    override fun compareTo(other: Location): Int =
        when {
            this is Index && other is Key -> -1
            this is Key && other is Index -> 1
            this is Index && other is Index -> index.compareTo(other.index)
            this is Key && other is Key -> key.compareTo(other.key)
            else -> 0
        }
}

public typealias Route = Collection<Location>

/** A route from strings (keys), ints (indices) and [Location]s: `Route("way", "to", 1)`. */
public fun Route(vararg locations: Any): Route =
    locations.map {
        when (it) {
            is String -> Location(it)
            is Int -> Location(it)
            is Location -> it
            else -> throw IllegalArgumentException("Only strings, ints and locations are supported in a route")
        }
    }

public val Location.key: String?
    get() = when (this) {
        is Location.Index -> null
        is Location.Key -> key
    }

public val Location.index: Int?
    get() = when (this) {
        is Location.Index -> index
        is Location.Key -> null
    }

public val Location.description: String
    get() = when (this) {
        is Location.Key -> key
        is Location.Index -> "$index"
    }

public val Location.stringValue: String get() = description
public val Location.intValue: Int? get() = index

public fun Location(stringValue: String): Location = Location.Key(stringValue)
public fun Location(intValue: Int): Location = Location.Index(intValue)

public operator fun Collection<Location>.compareTo(rhs: Collection<Location>): Int {
    val left = iterator()
    val right = rhs.iterator()
    while (left.hasNext() && right.hasNext()) {
        val order = left.next().compareTo(right.next())
        if (order != 0) return order
    }
    return size.compareTo(rhs.size)
}

// fun Sequence<Any?>.joined(separator: String = ".") =
//    asSequence().map { it.description }
