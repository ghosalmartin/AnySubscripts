package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration

/**
 * Turns a [Geyser] that streams whole documents ("gushes") into routed streams of any granularity,
 * sharing one document stream between every subscriber mapped to it and cancelling it when the
 * last one leaves.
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
    private val sourceIDs = hashMapOf<List<Location>, GushID>()
    private val gushSources = hashMapOf<GushID, GushSource>()

    private inner class GushSource(val job: Job, pending: Subscriber) {
        /** Subscribers waiting for this source's first gush; `null` once it has arrived. */
        var pending: MutableList<Subscriber>? = mutableListOf(pending)
        var referenceCount = 0
        var cancelToken: Any? = null
    }

    private inner class Subscriber(
        val route: List<Location>,
        val bufferingPolicy: BufferingPolicy,
        val producer: ProducerScope<Any?>,
    ) {
        /** The source this subscriber currently holds a reference on. */
        var sourceID: GushID? = null
        var job: Job? = null
        var isClosed = false

        /** Completes with `null` when the route is unmapped, or with the error that failed its gush. */
        val end = CompletableDeferred<Throwable?>()
    }

    private val subscribers = mutableSetOf<Subscriber>()

    /** Keeps an unreferenced source alive for [period] in case it is subscribed to again. */
    public suspend fun setCancellingGracePeriod(period: Duration): Unit =
        withContext(serial) { cancellingGracePeriod = period.coerceAtLeast(Duration.ZERO) }

    /** How many subscribers hold [id], or `null` if it is not being streamed. */
    public suspend fun referenceCount(id: GushID): Int? = withContext(serial) { gushSources[id]?.referenceCount }

    public fun stream(vararg route: Location, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        stream(route.toList(), bufferingPolicy)

    /**
     * Streams the value at [route], following the source's mapping of [route] to a gush as it
     * changes. Ends if the source maps [route] to `null`, and fails with the error of a source or
     * gush that fails; a gush that failed is dropped, so `retry` starts it afresh.
     */
    public fun stream(route: Route, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Any?> =
        channelFlow {
            val subscriber = Subscriber(route.toList(), bufferingPolicy, this)
            try {
                launch {
                    var unmapped = false
                    source.source(subscriber.route)
                        .takeWhile { (it != null).also { mapped -> unmapped = !mapped } }
                        .filterNotNull()
                        .collect { (id, srcRoute) -> withContext(serial) { onSource(id, srcRoute.toList(), subscriber) } }
                    if (unmapped) subscriber.end.complete(null)
                }
                subscriber.end.await()?.let { throw it }
                coroutineContext.cancelChildren()
            } finally {
                withContext(NonCancellable + serial) { close(subscriber) }
            }
        }.buffer(bufferingPolicy)

    // Everything below runs on `serial`.

    private fun onSource(id: GushID, srcRoute: List<Location>, subscriber: Subscriber) {
        if (subscriber.isClosed) return
        subscribers += subscriber
        val current = sourceIDs[srcRoute]
        if (current == id) {
            val pending = gushSources.getValue(id).pending
            if (pending != null) pending += subscriber else yield(subscriber, id)
            return
        }
        if (current != null) cancel(current)
        val job = scope.launch {
            try {
                source.stream(id).collect { gush -> onGush(id, srcRoute, gush) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                fail(id, error)
            }
        }
        sourceIDs[srcRoute] = id
        gushSources[id] = GushSource(job, subscriber)
    }

    private suspend fun onGush(id: GushID, srcRoute: List<Location>, gush: Any?) {
        store.set(srcRoute, gush)
        val gushSource = gushSources[id] ?: return
        val pending = gushSource.pending ?: return
        gushSource.pending = null
        pending.forEach { yield(it, id) }
    }

    /** Points [subscriber] at [id] and, the first time, starts forwarding its route from [store]. */
    private fun yield(subscriber: Subscriber, id: GushID) {
        if (subscriber.isClosed) return
        if (subscriber.sourceID != id) {
            count(id, +1)
            subscriber.sourceID?.let { count(it, -1) }
            subscriber.sourceID = id
        }
        if (subscriber.job == null) {
            subscriber.job = subscriber.producer.launch {
                store.stream(subscriber.route, subscriber.bufferingPolicy).collect { subscriber.producer.send(it) }
            }
        }
    }

    /** Drops the gush [id] and fails every subscriber waiting on it or holding it. */
    private fun fail(id: GushID, error: Throwable) {
        val gushSource = gushSources[id] ?: return
        val affected = subscribers.filter { it.sourceID == id } + gushSource.pending.orEmpty()
        cancel(id)
        affected.forEach { it.end.complete(error) }
    }

    private fun close(subscriber: Subscriber) {
        subscribers -= subscriber
        subscriber.isClosed = true
        subscriber.job?.cancel()
        subscriber.sourceID?.let { count(it, -1) }
        subscriber.sourceID = null
    }

    private fun count(id: GushID, change: Int) {
        val gushSource = gushSources[id] ?: return
        gushSource.referenceCount = maxOf(0, gushSource.referenceCount + change)
        when {
            gushSource.referenceCount > 0 -> gushSource.cancelToken = null
            cancellingGracePeriod > Duration.ZERO -> {
                val token = Any()
                gushSource.cancelToken = token
                scope.launch {
                    delay(cancellingGracePeriod)
                    if (gushSources[id] === gushSource && gushSource.cancelToken === token) cancel(id)
                }
            }
            else -> cancel(id)
        }
    }

    private fun cancel(id: GushID) {
        gushSources.remove(id)?.job?.cancel()
        sourceIDs.values.removeAll { it == id }
    }
}
