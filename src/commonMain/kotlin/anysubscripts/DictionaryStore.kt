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

/**
 * Per-key streams, batch updates and atomic, nestable transactions over a map. Confined to one
 * serial lane, and re-entrant, exactly like [Store].
 */
public class DictionaryStore<Key, Value>(
    dictionary: Map<Key, Value> = emptyMap(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    /** Updates applied in order by [batch]. */
    public class BatchUpdates<Key, Value> : Iterable<Pair<Key, Value?>> {

        private val updates = mutableListOf<Pair<Key, Value?>>()

        public fun set(key: Key, value: Value?) {
            updates += key to value
        }

        /** The last value set for [key]; throws [Error.NilAt] if there is none, or it was null. */
        public fun get(key: Key): Value =
            updates.lastOrNull { it.first == key }?.second ?: throw Error.NilAt(key)

        override fun iterator(): Iterator<Pair<Key, Value?>> = updates.iterator()
    }

    public sealed class Error(message: String) : Exception(message) {
        public class NilAt(public val key: Any?) : Error("Nothing at key $key")
        public class Casting(public val key: Any?, public val value: Any?, public val to: String) : Error("Cannot cast $value at key $key to $to")
    }

    private val serial = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)

    private val data = LinkedHashMap(dictionary)
    private val subscriptions = mutableMapOf<Key, MutableMap<Int, SendChannel<Value?>>>()
    private val transactionUpdates = mutableMapOf<Int, MutableList<Pair<Key, Value?>>>()
    private var transactionLevel = 0
    private var count = 0

    /** A copy of the whole dictionary. */
    public suspend fun dictionary(): Map<Key, Value> = withContext(serial) { LinkedHashMap(data) }

    /** The value at [key] when this call ran, then every change to it. Collect it once. */
    public suspend fun stream(key: Key, bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Value?> {
        val channel = bufferingPolicy.channel<Value?>()
        subscribing(channel) {
            withContext(serial) {
                channel.trySend(data[key])
                val id = ++count
                subscriptions.getOrPut(key) { mutableMapOf() }[id] = channel
                channel.invokeOnClose { scope.launch { remove(key, id) } }
            }
        }
        return channel.consumeAsFlow()
    }

    /** The value at [key]; throws [Error.NilAt] if there is none. */
    public suspend fun get(key: Key): Value =
        withContext(serial) { data[key] ?: throw Error.NilAt(key) }

    public suspend fun set(key: Key, value: Value?): Unit =
        withContext(serial) {
            if (transactionLevel > 0) {
                transactionUpdates.getOrPut(transactionLevel) { mutableListOf() } += key to value
            } else {
                write(key, value)
                subscriptions[key]?.values?.forEach { it.trySend(value) }
            }
        }

    public suspend fun batch(updates: Iterable<Pair<Key, Value?>>): Unit =
        withContext(serial) { applyBatch(updates) }

    /**
     * Runs [updates] and applies every `set` made inside it as one batch, or none of them if it
     * throws, in which case the exception is rethrown. Transactions nest; only the outermost one
     * publishes.
     */
    public suspend fun transaction(updates: suspend DictionaryStore<Key, Value>.() -> Unit): Unit =
        withContext(serial) {
            transactionLevel += 1
            try {
                this@DictionaryStore.updates()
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

    public suspend fun transactionLevel(): Int = withContext(serial) { transactionLevel }

    public suspend fun isInTransaction(): Boolean = transactionLevel() > 0

    // Everything below runs on `serial` and never suspends.

    private fun write(key: Key, value: Value?) {
        if (value == null) data.remove(key) else data[key] = value
    }

    private fun applyBatch(updates: Iterable<Pair<Key, Value?>>) {
        val keys = LinkedHashSet<Key>()
        updates.forEach { (key, value) ->
            write(key, value)
            keys += key
        }
        keys.forEach { key ->
            val value = data[key]
            subscriptions[key]?.values?.forEach { it.trySend(value) }
        }
    }

    private fun remove(key: Key, id: Int) {
        val subject = subscriptions[key] ?: return
        subject.remove(id)
        if (subject.isEmpty()) subscriptions.remove(key)
    }
}

/** The value at [key] as an [A]; throws [DictionaryStore.Error.NilAt] or [DictionaryStore.Error.Casting]. */
public suspend inline fun <Key, reified A> DictionaryStore<Key, *>.getAs(key: Key): A =
    get(key).let { it as? A ?: throw DictionaryStore.Error.Casting(key, it, A::class.simpleName ?: "?") }
