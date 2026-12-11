package anysubscripts

internal val <T> Collection<T>.unlessEmpty: Collection<T>?
    get() = ifEmpty { null }

/** Every proper ancestor of this route, nearest first, ending with the root: `[a, b, c]` gives `[a, b]`, `[a]`, `[]`. */
internal val <T> Collection<T>.lineage: List<List<T>>
    get() = (size - 1 downTo 0).map { take(it) }

internal val <T> Collection<T>.dropFirst: Collection<T>
    get() = drop(1)
