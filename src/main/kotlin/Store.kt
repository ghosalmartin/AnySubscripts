import any.any
import any.get
import any.set
import any.snapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tree.Tree

typealias BatchUpdates = MutableList<Pair<Route, Any?>>
typealias TransactionalLevel = Int
typealias ID = Int
typealias Subject = MutableMap<ID, SendChannel<Any?>>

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
class Store(dispatcher: CoroutineDispatcher = Dispatchers.Default) {

    private val serial = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)

    private val data: Any? by any()
    private val subscriptions = Tree<Location, Subject>()
    private val transactionUpdates = mutableMapOf<TransactionalLevel, BatchUpdates>()
    private var transactionLevel = 0
    private var count = 0

    suspend fun stream(vararg route: Location, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        stream(route.toList(), bufferingPolicy)

    /**
     * Subscribes to [route] immediately: the returned flow starts with
     * the value at [route] when this call ran, then every change after it. It can be collected once.
     */
    suspend fun stream(route: Route, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        withContext(serial) {
            val route = route.toList()
            val channel = bufferingPolicy.channel<Any?>()
            channel.trySend(data[route].snapshot())
            val id = ++count
            // `put`, not `[id] =`: the explicit `any.set` import would shadow MutableMap.set.
            subscriptions[route, mutableMapOf()]!!.put(id, channel)
            channel.invokeOnClose { scope.launch { remove(route, id) } }
            channel.consumeAsFlow()
        }

    suspend fun set(vararg route: Location, value: Any?) = set(route.toList(), value)

    suspend fun set(route: Route, value: Any?): Unit =
        withContext(serial) {
            val route = route.toList()
            if (transactionLevel > 0) {
                transactionUpdates.getOrPut(transactionLevel) { mutableListOf() } += route to value
            } else {
                data[route] = value
                didSet(route, value)
            }
        }

    suspend fun batch(updates: List<Pair<Route, Any?>>): Unit =
        withContext(serial) { applyBatch(updates) }

    suspend fun get(vararg route: Location): Any? = get(route.toList())

    suspend fun get(route: Route? = null): Any? =
        withContext(serial) { (if (route == null) data else data[route]).snapshot() }

    /**
     * Runs [updates] and applies every `set` made inside it as one batch, or none of them if it
     * throws, in which case the exception is rethrown. Transactions nest; only the outermost one
     * publishes. Other callers can run while [updates] is suspended, and their sets
     * join the open transaction.
     */
    suspend fun transaction(updates: suspend Store.() -> Unit): Unit =
        withContext(serial) {
            transactionLevel += 1
            try {
                this@Store.updates()
            } catch (exception: Throwable) {
                transactionUpdates.remove(transactionLevel)
                transactionLevel -= 1
                throw exception
            }
            val levelUpdates = transactionUpdates.remove(transactionLevel) ?: mutableListOf()
            transactionLevel -= 1
            if (transactionLevel > 0) {
                transactionUpdates.getOrPut(transactionLevel) { mutableListOf() } += levelUpdates
            } else {
                applyBatch(levelUpdates)
            }
        }

    suspend fun transactionalLevel(): Int = withContext(serial) { transactionLevel }

    // Everything below runs on `serial` and never suspends.

    private fun didSet(route: List<Location>, value: Any?) {
        route.lineage.reversed().forEach { ancestor ->
            subscriptions[ancestor]?.let { notify(it, data[ancestor]) }
        }
        subscriptions.getTree(route)?.traverse { subRoute, subject ->
            subject?.let { notify(it, value[subRoute]) }
        }
    }

    private fun applyBatch(updates: List<Pair<Route, Any?>>) {
        val routes = mutableSetOf<List<Location>>()
        updates.forEach { (route, value) ->
            data[route] = value
            routes += subscriptions.routes(route).filter { subscriptions[it] != null }
        }
        routes.sortedWith { route1, route2 -> route1.compareTo(route2) }
            .forEach { route -> subscriptions[route]?.let { notify(it, data[route]) } }
    }

    private fun notify(subject: Subject, value: Any?) {
        val snapshot = value.snapshot()
        subject.values.forEach { it.trySend(snapshot) }
    }

    private fun remove(route: List<Location>, id: ID) {
        val subject = subscriptions[route] ?: return
        subject.remove(id)
        if (subject.isEmpty()) {
            subscriptions[route] = null as Subject?
        }
    }
}
