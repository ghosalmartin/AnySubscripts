package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

public typealias BatchUpdates = MutableList<Pair<Route, Any?>>
internal typealias TransactionalLevel = Int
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
    private val transactionUpdates = mutableMapOf<TransactionalLevel, BatchUpdates>()
    private var transactionLevel = 0
    private var count = 0

    public suspend fun stream(vararg route: Location, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        stream(route.toList(), bufferingPolicy)

    /**
     * Subscribes to [route] immediately: the returned flow starts with
     * the value at [route] when this call ran, then every change after it. It can be collected once.
     */
    public suspend fun stream(route: Route, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> {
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
        return channel.consumeAsFlow()
    }

    public suspend fun set(vararg route: Location, value: Any?): Unit = set(route.toList(), value)

    public suspend fun set(route: Route, value: Any?) {
        val route = route.toList()
        val value = value.frozen()
        withContext(serial) {
            if (transactionLevel > 0) {
                transactionUpdates.getOrPut(transactionLevel) { mutableListOf() } += route to value
            } else {
                data = data.setting(route, value)
                didSet(route, value)
            }
        }
    }

    public suspend fun batch(updates: List<Pair<Route, Any?>>) {
        val updates = updates.map { (route, value) -> route to value.frozen() }
        withContext(serial) { applyBatch(updates) }
    }

    public suspend fun get(vararg route: Location): Any? = get(route.toList())

    /** The committed value at [route]; reads the current tree directly, without waiting for the lane. */
    public suspend fun get(route: Route? = null): Any? = data.let { if (route == null) it else it[route] }

    /**
     * Runs [updates] and applies every `set` made inside it as one batch, or none of them if it
     * throws, in which case the exception is rethrown. Transactions nest; only the outermost one
     * publishes. Other callers can run while [updates] is suspended, and their sets
     * join the open transaction.
     */
    public suspend fun transaction(updates: suspend Store.() -> Unit): Unit =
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

    /** How many subscriptions are open; for tests. */
    internal suspend fun subscriptionCount(): Int = withContext(serial) {
        var count = 0
        subscriptions.traverse { _, subject -> count += subject?.size ?: 0 }
        count
    }

    public suspend fun transactionalLevel(): Int = withContext(serial) { transactionLevel }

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
            data = data.setting(route, value)
            routes += subscriptions.routes(route).filter { subscriptions[it] != null }
        }
        routes.sortedWith { route1, route2 -> route1.compareTo(route2) }
            .forEach { route -> subscriptions[route]?.let { notify(it, data[route]) } }
    }

    private fun notify(subject: Subject, value: Any?) {
        subject.values.forEach { it.trySend(value) }
    }

    private fun remove(route: List<Location>, id: ID) {
        val subject = subscriptions[route] ?: return
        subject.remove(id)
        if (subject.isEmpty()) {
            subscriptions[route] = null as Subject?
        }
    }
}
