package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

public typealias BatchUpdates = MutableList<Pair<Route, Any?>>
internal typealias ID = Int
internal typealias Subject = MutableMap<ID, SendChannel<Any?>>

/**
 * Routed streams, batch updates and atomic, nestable transactions over an `Any?` tree.
 *
 * All state is confined to [serial], which runs one coroutine at a time and is released whenever
 * that coroutine suspends. That makes the store re-entrant: a `set` or `get`
 * made from inside a [transaction] runs straight away instead of deadlocking. Nothing that holds
 * [serial] ever suspends on a subscriber; see [BufferingPolicy].
 *
 * Pass a test dispatcher (e.g. `StandardTestDispatcher(testScheduler)`) to make every interleaving
 * deterministic.
 */
public class Store(dispatcher: CoroutineDispatcher = Dispatchers.Default) {

    private val serial = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)

    /** Only written on [serial]; read from anywhere, since every write replaces it with a new immutable tree. */
    @Volatile
    private var data: Any? = null
    private val subscriptions = Tree<Location, Subject>()
    private val transactions = Transactions<Pair<List<Location>, Any?>>()
    private var count = 0
    /** How many places in [subscriptions] batches have looked at. */
    private var walked = 0L

    public suspend fun stream(vararg route: Location, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        stream(route.toList(), bufferingPolicy)

    /**
     * Subscribes to [route] immediately: the returned flow starts with
     * the value at [route] when this call ran, then every change after it; a write that leaves [route] with an equal
     * value, its maps' keys in the order they were, is not a change. It can be collected once, and must be: the
     * subscription ends when its collection does, so a flow that is never collected keeps it open.
     */
    public suspend fun stream(route: Route, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        open(route, bufferingPolicy).consumeAsFlow()

    /**
     * Subscribes [route] as [stream] does, giving the channel itself: closing it ends the subscription once the values
     * already in it have been received.
     */
    internal suspend fun open(route: Route, bufferingPolicy: BufferingPolicy): Channel<Any?> {
        val route = route.toList()
        val channel = bufferingPolicy.channel<Any?>()
        subscribing(channel) {
            withContext(serial) {
                channel.trySend(data[route])
                val id = ++count
                subscriptions[route, mutableMapOf()]!![id] = channel
                channel.invokeOnClose { scope.launch { remove(route, id) } }
            }
        }
        return channel
    }

    public suspend fun set(vararg route: Location, value: Any?): Unit = set(route.toList(), value)

    /**
     * Sets [route] to [value]. Each call hops to the store's lane and back, which costs far more than the write
     * itself: to write many values, use one [batch] or [transaction], which hops once.
     */
    public suspend fun set(route: Route, value: Any?): Unit = set(route, value, transactions.current())

    /** Sets [route] straight away, whatever transaction the caller is in; for writes made on others' behalf. */
    internal suspend fun setOutsideTransactions(route: Route, value: Any?): Unit = set(route, value, null)

    private suspend fun set(route: Route, value: Any?, transaction: Transactions<Pair<List<Location>, Any?>>.Open?) {
        val route = route.toList()
        val value = value.frozen()
        withContext(serial) {
            if (transaction != null) {
                transaction.updates += route to value
            } else {
                val before = data
                data = data.setting(route, value)
                didSet(route, before)
            }
        }
    }

    public suspend fun batch(updates: List<Pair<Route, Any?>>) {
        val updates = updates.map { (route, value) -> route to value.frozen() }
        withContext(serial) { applyBatch(updates) }
    }

    /** Removes what is at [routes] but for what is at [keeping], below them, as one change: streams of what is kept hear nothing. */
    internal suspend fun clear(routes: List<Route>, keeping: List<Route>): Unit =
        withContext(serial) { applyBatch(routes.map { it to null } + keeping.map { it to data[it] }) }

    public suspend fun get(vararg route: Location): Any? = get(route.toList())

    /** The committed value at [route]; reads the current tree directly, without waiting for the lane. */
    public suspend fun get(route: Route? = null): Any? = data.let { if (route == null) it else it[route] }

    /**
     * Runs [updates] and applies every `set` made inside it as one batch, or none of them if it
     * throws, in which case the exception is rethrown. Transactions nest; only the outermost one
     * publishes. A transaction belongs to the coroutine that opened it: sets made meanwhile by
     * other callers apply straight away, and their own transactions stay separate.
     */
    public suspend fun transaction(updates: suspend Store.() -> Unit): Unit =
        transactions.run(serial, { this.updates() }) { applyBatch(it) }

    /** How many subscriptions are open; for tests. */
    internal suspend fun subscriptionCount(): Int = withContext(serial) {
        var count = 0
        subscriptions.traverse { _, subject -> count += subject?.size ?: 0 }
        count
    }

    /** How many places in the subscriptions batches have looked at; for tests. */
    internal suspend fun walked(): Long = withContext(serial) { walked }

    /** The subscriptions themselves; for tests. */
    internal suspend fun subscriptionTree(): Tree<Location, Subject> = withContext(serial) { subscriptions }

    /** How deeply the calling coroutine is nested in this store's transactions. */
    public suspend fun transactionalLevel(): Int = transactions.current()?.level ?: 0

    // Everything below runs on `serial` and never suspends.

    private fun didSet(route: List<Location>, before: Any?) {
        // A write that changed nothing gives back the tree it was made on; one that changed anything changed every
        // value above its route.
        if (data === before) return
        // The streams above the route, the root's first, then those at and below it: down the subscriptions and the
        // value side by side, so each stream costs one step rather than a walk from the top.
        var tree: Tree<Location, Subject>? = subscriptions
        var old = before
        var new = data
        for (location in route) {
            if (tree == null) break
            tree()?.let { notify(it, new) }
            old = old[location]
            new = new[location]
            tree = tree.at(location)
        }
        tree?.let { didSet(it, old, new) }
        displaced(route, before).forEach { subscriptions[it]?.let { subject -> notify(subject, data[it]) } }
    }

    /** Tells the streams in [tree] whose value changed from [old] to [new]; what did not change is not walked. */
    private fun didSet(tree: Tree<Location, Subject>, old: Any?, new: Any?) {
        if (old === new) return
        tree()?.let {
            if (old.isSameAs(new)) return
            notify(it, new)
        }
        tree.forEachBranch { location, branch -> didSet(branch, old[location], new[location]) }
    }

    private fun applyBatch(updates: List<Pair<Route, Any?>>) {
        val start = data
        val written = LinkedHashSet<List<Location>>()
        val displaced = mutableSetOf<List<Location>>()
        updates.forEach { (route, value) ->
            val route = route.toList()
            val before = data
            data = data.setting(route, value)
            written += route
            displaced += displaced(route, before)
        }
        if (data === start) return
        // The streams above each written route and those at and below it whose value changed, each looked at once
        // however many updates wrote there or above it, and nothing below a value that was left as it was.
        val changed = HashMap<List<Location>, Any?>()
        val above = HashSet<List<Location>>()
        written.forEach { route ->
            var tree: Tree<Location, Subject>? = subscriptions
            var old = start
            var new = data
            for (depth in route.indices) {
                if (tree == null) break
                if (tree() != null) {
                    val ancestor = route.subList(0, depth)
                    if (above.add(ancestor)) {
                        walked++
                        if (!old.isSameAs(new)) changed[ancestor] = new
                    }
                }
                old = old[route[depth]]
                new = new[route[depth]]
                tree = tree.at(route[depth])
            }
            if (tree != null && route.indices.none { route.subList(0, it) in written }) {
                changed(tree, route.toMutableList(), old, new, changed)
            }
        }
        displaced.forEach { if (it !in changed && !start[it].isSameAs(data[it])) changed[it] = data[it] }
        changed.keys.sortedWith { route1, route2 -> route1.compareTo(route2) }
            .forEach { route -> subscriptions[route]?.let { notify(it, changed[route]) } }
    }

    /** Puts in [changed] the streams in [tree], which is at [route], whose value changed from [old] to [new]. */
    private fun changed(tree: Tree<Location, Subject>, route: MutableList<Location>, old: Any?, new: Any?, changed: MutableMap<List<Location>, Any?>) {
        walked++
        if (old === new) return
        if (tree() != null) {
            if (old.isSameAs(new)) return
            changed[route.toList()] = new
        }
        tree.forEachBranch { location, branch ->
            route.add(location)
            changed(branch, route, old[location], new[location], changed)
            route.removeAt(route.lastIndex)
        }
    }

    /**
     * The subscribed routes beside [route] that lost their values because writing [route] turned a container above it
     * into another kind, a map into a list or the reverse, dropping everything that was in it.
     */
    private fun displaced(route: List<Location>, before: Any?): List<List<Location>> {
        var depth = 0
        var old = before
        while (depth < route.size) {
            val location = route[depth]
            val flips = (old is List<*> && location is Location.Key) || (old is Map<*, *> && location is Location.Index && location.index >= 0)
            if (flips) break
            if (location is Location.Index && location.index < 0) return emptyList()
            old = old[listOf(location)] ?: return emptyList()
            depth++
        }
        if (depth == route.size) return emptyList()
        val ancestor = route.subList(0, depth)
        val tree = subscriptions.getTree(ancestor) ?: return emptyList()
        val found = mutableListOf<List<Location>>()
        fun walk(tree: Tree<Location, Subject>, at: List<Location>, value: Any?) {
            if (value == null) return
            val onRoute = at.size <= route.size && route.subList(0, at.size) == at
            if (onRoute && at.size == route.size) return
            if (!onRoute && tree() != null) found += at
            tree.forEachBranch { location, branch -> walk(branch, at + location, value[listOf(location)]) }
        }
        walk(tree, ancestor, old)
        return found
    }

    private fun notify(subject: Subject, value: Any?) {
        subject.values.forEach { it.trySend(value) }
    }

    private fun remove(route: List<Location>, id: ID) {
        val subject = subscriptions[route] ?: return
        subject.remove(id)
        if (subject.isEmpty()) {
            subscriptions[route] = null as Subject?
            subscriptions.prune(route)
        }
    }
}
