package anysubscripts

public data class Tree<Key, Value>(
    private var value: Value? = null,
    private var branches: MutableMap<Key, Tree<Key, Value>> = mutableMapOf()
) where Key : Comparable<Key> {

    public operator fun invoke(): Value? = value

    public operator fun invoke(value: Value?) {
        this.value = value
    }

    public operator fun get(vararg route: Key, defaultValue: Value? = null): Value? =
        get(route.toList(), defaultValue)

    public operator fun <Route> get(route: Route, defaultValue: Value? = null): Value? where Route : Collection<Key> =
        defaultValue?.let {
            getValueWithDefault(route, defaultValue)
        } ?: getValue(route)

    public operator fun <Route> set(route: Route, newValue: Value?) where Route : Collection<Key> {
        setValue(route, newValue)
    }

    public operator fun set(vararg route: Key, newValue: Value?) {
        set(route.toList(), newValue)
    }

    public operator fun set(vararg route: Key, newTree: Tree<Key, Value>?) {
        setTree(route.toList(), newTree)
    }

    public fun <Route> getTree(
        route: Route,
        defaultTree: Tree<Key, Value>? = null
    ): Tree<Key, Value>? where Route : Collection<Key> =
        defaultTree?.let {
            getTreeWithDefault(route, it)
        } ?: getTree(route)

    private fun <Route> getValueWithDefault(route: Route, defaultValue: Value): Value? where Route : Collection<Key> =
        getValue(route) ?: run {
            setValue(route, defaultValue)
            defaultValue
        }

    private fun <Route> getTreeWithDefault(
        route: Route,
        defaultTree: Tree<Key, Value>
    ): Tree<Key, Value> where Route : Collection<Key> =
        getTree(route) ?: kotlin.run {
            setTree(route, defaultTree)
            defaultTree
        }

    private fun <Route> getValue(route: Route): Value? where Route : Collection<Key> =
        getTree(route)?.value

    private fun <Route> setValue(route: Route, newValue: Value?) where Route : Collection<Key> {
        branch(route).value = newValue
    }

    private fun <Route> getTree(route: Route): Tree<Key, Value>? where Route : Collection<Key> {
        var tree = this
        for (key in route) tree = tree.branches[key] ?: return null
        return tree
    }

    private fun <Route> setTree(route: Route, newValue: Tree<Key, Value>?) where Route : Collection<Key> {
        val tree = branch(route)
        tree.value = newValue?.value
        tree.branches = newValue?.branches ?: mutableMapOf()
    }

    /** The tree at [route], made if it is not there. */
    private fun <Route> branch(route: Route): Tree<Key, Value> where Route : Collection<Key> {
        var tree = this
        for (key in route) tree = tree.branches.getOrPut(key) { Tree() }
        return tree
    }

    internal fun at(key: Key): Tree<Key, Value>? = branches[key]

    internal fun forEachBranch(operation: (Key, Tree<Key, Value>) -> Unit) {
        branches.forEach { (key, branch) -> operation(key, branch) }
    }

    /** Removes the branches along [route] that hold nothing, deepest first, so routes no longer used cost nothing. */
    internal fun <Route> prune(route: Route) where Route : Collection<Key> {
        val trees = ArrayList<Tree<Key, Value>>(route.size + 1)
        trees += this
        for (key in route) trees += trees.last().branches[key] ?: break
        val keys = route.take(trees.size - 1)
        for (depth in keys.indices.reversed()) {
            val branch = trees[depth + 1]
            if (branch.value != null || branch.branches.isNotEmpty()) return
            trees[depth].branches.remove(keys[depth])
        }
    }

    public fun <Route> routes(route: Route): List<List<Key>> where Route : Collection<Key> {
        val o = route.lineage.reversed().toMutableList()
        val subTree: Tree<Key, Value>? = getTree(route)
        subTree?.traverse { subRoute: Collection<Key>, _: Value? ->
            o.add(route + subRoute)
        }
        return o
    }

    public fun traverse(
        sorted: Boolean = true,
        operation: (route: Collection<Key>, value: Value?) -> Unit
    ) {
        traverse(
            sorted = sorted,
            route = emptyList(),
            tree = this,
            operation = operation
        )
    }

    private fun traverse(
        sorted: Boolean = true,
        route: Collection<Key>,
        tree: Tree<Key, Value>,
        operation: (route: Collection<Key>, value: Value?) -> Unit
    ) {
        operation(route, tree.value)
        val branches = tree.branches.entries.toList()
        (if (sorted) branches.sortedWith { t1, t2 -> t1.key.compareTo(t2.key) } else branches)
            .forEach { (key, tree) ->
                traverse(sorted = sorted, route = route + listOf(key), tree = tree, operation = operation)
            }
    }
}
