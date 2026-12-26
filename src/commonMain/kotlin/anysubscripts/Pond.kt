package anysubscripts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration

/**
 * Turns a [Geyser] that streams whole documents ("gushes") into routed streams of any granularity,
 * sharing one document stream between every subscriber mapped to it and cancelling it when the
 * last one leaves. A document is kept in [store] only while it is streamed: it is removed when its
 * stream is cancelled, which is after the grace period if there is one, or when it ends and those
 * it ended have read its last value.
 *
 * State is confined to [serial] in the same way as [Store].
 */
public class Pond<GushID : Any>(
    private val source: Geyser<GushID>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    public val store: Store = Store(dispatcher),
) {

    private val serial = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)

    private var cancellingGracePeriod = Duration.ZERO

    /** The document currently written to each store route. */
    private val owners = hashMapOf<List<Location>, GushID>()
    private val gushes = hashMapOf<GushID, Gush>()

    /** One document being streamed. A fresh one is made each time a document is streamed again. */
    private inner class Gush(val id: GushID) {
        lateinit var job: Job
        /** Where in [store] this document is written. */
        val routes = linkedSetOf<List<Location>>()
        /** Everyone mapped to this document, whether or not its first value has arrived; the reference count. */
        val subscribers = linkedSetOf<Subscriber>()
        var hasValue = false
        var value: Any? = null
        /** Waits out the grace period of a document nobody is mapped to; cancelled if somebody is again. */
        var cancelling: Job? = null
    }

    /** A document that ended, whose value stays in [store] until the last of those it ended has read it. */
    private inner class Ended(val routes: List<List<Location>>, val reading: MutableSet<Subscriber>)

    private sealed interface End {
        data object Unmapped : End
        data object Completed : End
        data class Failed(val error: Throwable) : End
    }

    private inner class Subscriber(
        val route: List<Location>,
        val bufferingPolicy: BufferingPolicy,
        val producer: ProducerScope<Any?>,
    ) {
        /** The document this subscriber is mapped to; always one whose [Gush.subscribers] holds it. */
        var gush: Gush? = null
        /** The documents that ended while this subscriber was mapped to them. */
        val ended = mutableListOf<Ended>()
        var forwarding: Job? = null
        /** The store subscription [forwarding] delivers from. */
        var delivering: Channel<Any?>? = null
        /** Set once the subscriber is ending: [forwarding] delivers what it has and stops. */
        var draining = false
        var isClosed = false
        val end = CompletableDeferred<End>()

        /** The last value delivered, written only by [forwarding]. */
        var hasSent = false
        var lastSent: Any? = null
    }

    /** Keeps an unreferenced source alive for [period] in case it is subscribed to again. */
    public suspend fun setCancellingGracePeriod(period: Duration): Unit =
        withContext(serial) { cancellingGracePeriod = period.coerceAtLeast(Duration.ZERO) }

    /** How many subscribers are mapped to [id], or `null` if it is not being streamed. */
    public suspend fun referenceCount(id: GushID): Int? = withContext(serial) { gushes[id]?.subscribers?.size }

    public fun stream(vararg route: Location, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        stream(route.toList(), bufferingPolicy)

    /**
     * Streams the value at [route], following the source's mapping of [route] to a gush as it
     * changes. Ends if the source maps [route] to `null` or the gush completes, and fails with the
     * error of a source or gush that fails; a gush that failed is dropped, so `retry` starts it afresh.
     */
    public fun stream(route: Route, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        channelFlow {
            val subscriber = Subscriber(route.toList(), bufferingPolicy, this)
            try {
                launch {
                    try {
                        var unmapped = false
                        source.source(subscriber.route)
                            .takeWhile { (it != null).also { mapped -> unmapped = !mapped } }
                            .filterNotNull()
                            .collect { (id, srcRoute) -> withContext(serial) { onSource(id, srcRoute.toList(), subscriber) } }
                        if (unmapped) subscriber.end.complete(End.Unmapped)
                    } catch (error: Throwable) {
                        // A CancellationException from the source itself, such as a timeout, is a failure too.
                        if (!currentCoroutineContext().isActive) throw error
                        subscriber.end.complete(End.Failed(error))
                    }
                }
                when (val end = subscriber.end.await()) {
                    is End.Failed -> throw end.error
                    End.Completed -> sendFinalValue(subscriber)
                    End.Unmapped -> if (subscriber.forwarding != null) sendFinalValue(subscriber)
                }
                coroutineContext.cancelChildren()
            } finally {
                withContext(NonCancellable + serial) { close(subscriber) }
            }
        }.buffer(bufferingPolicy)

    /**
     * Delivers what is still on its way to the subscriber, then the value its route was left with, unless it already has
     * it.
     */
    private suspend fun ProducerScope<Any?>.sendFinalValue(subscriber: Subscriber) {
        withContext(serial) {
            subscriber.draining = true
            subscriber.delivering?.close()
        }
        subscriber.forwarding?.join()
        val final = store.get(subscriber.route)
        if (!subscriber.hasSent || subscriber.lastSent != final) send(final)
    }

    // Everything below runs on `serial`.

    private suspend fun onSource(id: GushID, srcRoute: List<Location>, subscriber: Subscriber) {
        if (subscriber.isClosed) return

        owners[srcRoute]?.takeIf { it != id }?.let { gushes[it]?.routes?.remove(srcRoute) }
        owners[srcRoute] = id

        val gush = gushes[id] ?: start(id)
        val isNewRoute = gush.routes.add(srcRoute)

        if (subscriber.gush !== gush) {
            subscriber.gush?.let { detach(subscriber, it) }
            gush.subscribers += subscriber
            gush.cancelling?.cancel()
            gush.cancelling = null
            subscriber.gush = gush
        }

        if (!gush.hasValue) return
        if (isNewRoute) {
            store.setOutsideTransactions(srcRoute, gush.value)
            if (gushes[id] !== gush || subscriber.gush !== gush) return
        }
        forward(subscriber)
    }

    private fun start(id: GushID): Gush {
        val gush = Gush(id)
        gushes[id] = gush
        gush.job = scope.launch {
            val end = try {
                source.stream(id).collect { onGush(gush, it) }
                End.Completed
            } catch (error: Throwable) {
                // Only this job being cancelled is a cancellation; anything else thrown, even a
                // CancellationException such as a timeout inside the geyser, fails the gush.
                if (!currentCoroutineContext().isActive) {
                    // Whatever a document throws as it is cancelled, it is no longer anyone's to hear.
                    if (error is CancellationException) throw error
                    return@launch
                }
                End.Failed(error)
            }
            end(gush, end)
        }
        return gush
    }

    private suspend fun onGush(gush: Gush, value: Any?) {
        if (gushes[gush.id] !== gush) return
        // Frozen here, once, rather than by the store each time the document is written to one of its routes.
        val value = value.frozen()
        gush.value = value
        gush.hasValue = true
        // Every route in one hop to the store. A route handed to another document meanwhile is written by that
        // document after this, so it keeps the new one.
        val routes = gush.routes.filter { owners[it] == gush.id }
        when (routes.size) {
            0 -> {}
            1 -> store.setOutsideTransactions(routes.single(), value)
            else -> store.batch(routes.map { it to value })
        }
        if (gushes[gush.id] !== gush) return
        gush.subscribers.toList().forEach { forward(it) }
    }

    /** Starts delivering the subscriber's route from [store], once. */
    private fun forward(subscriber: Subscriber) {
        if (subscriber.isClosed || subscriber.forwarding != null) return
        subscriber.forwarding = subscriber.producer.launch {
            val channel = store.open(subscriber.route, subscriber.bufferingPolicy)
            val closed = withContext(serial) {
                subscriber.delivering = channel
                subscriber.isClosed || subscriber.draining
            }
            if (closed) channel.close()
            channel.consumeAsFlow().collect {
                subscriber.producer.send(it)
                subscriber.lastSent = it
                subscriber.hasSent = true
            }
        }
    }

    /** Drops [gush], which completed or failed, and ends everyone mapped to it. */
    private fun end(gush: Gush, end: End) {
        if (gushes[gush.id] !== gush) return
        val affected = gush.subscribers.toList()
        val ended = Ended(written(gush), affected.toMutableSet())
        remove(gush)
        if (affected.isEmpty()) evict(ended.routes)
        affected.forEach {
            it.gush = null
            it.ended += ended
            it.end.complete(end)
        }
    }

    private fun close(subscriber: Subscriber) {
        subscriber.isClosed = true
        subscriber.forwarding?.cancel()
        subscriber.gush?.let { detach(subscriber, it) }
        subscriber.ended.forEach {
            it.reading -= subscriber
            if (it.reading.isEmpty()) evict(it.routes)
        }
        subscriber.ended.clear()
    }

    private fun detach(subscriber: Subscriber, gush: Gush) {
        gush.subscribers -= subscriber
        if (subscriber.gush === gush) subscriber.gush = null
        if (gush.subscribers.isNotEmpty() || gushes[gush.id] !== gush) return
        if (cancellingGracePeriod > Duration.ZERO) {
            val period = cancellingGracePeriod
            gush.cancelling?.cancel()
            gush.cancelling = scope.launch {
                delay(period)
                if (gush.subscribers.isEmpty()) cancel(gush)
            }
        } else {
            cancel(gush)
        }
    }

    private fun cancel(gush: Gush) {
        if (gushes[gush.id] !== gush) return
        val routes = written(gush)
        remove(gush)
        gush.job.cancel()
        evict(routes)
    }

    /**
     * The routes that are [gush]'s to write to. Whether or not it has yet: one that never got a value may have been
     * handed a route another document wrote to before it.
     */
    private fun written(gush: Gush): List<List<Location>> = gush.routes.filter { owners[it] == gush.id }

    /**
     * Removes from [store] what a document nobody streams any more left at [routes], unless another document has
     * them now, so the store holds only what is being streamed.
     */
    private fun evict(routes: List<List<Location>>) {
        if (routes.isEmpty()) return
        scope.launch {
            // A document that takes a route after this writes after this, so its value stays.
            val free = routes.filter { it !in owners }
            if (free.isEmpty()) return@launch
            // A document still streamed at a route below one of these stays where it is.
            val below = owners.keys.filter { owned ->
                gushes[owners[owned]]?.hasValue == true && free.any { owned.size > it.size && owned.subList(0, it.size) == it }
            }
            store.clear(free, keeping = below)
        }
    }

    private fun remove(gush: Gush) {
        gushes.remove(gush.id)
        gush.cancelling?.cancel()
        gush.cancelling = null
        gush.routes.forEach { if (owners[it] == gush.id) owners.remove(it) }
        gush.subscribers.clear()
    }
}
