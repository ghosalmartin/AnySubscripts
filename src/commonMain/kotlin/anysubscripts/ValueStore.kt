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
 * A single value that can be read, replaced and streamed. Confined to one serial lane like [Store].
 */
public class ValueStore<Value>(initialValue: Value, dispatcher: CoroutineDispatcher = Dispatchers.Default) {

    private val serial = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)

    private var value: Value = initialValue
    private var count = 0
    private val subscribers = mutableMapOf<Int, SendChannel<Value>>()

    public suspend fun value(): Value = withContext(serial) { value }

    public suspend fun set(newValue: Value): Unit =
        withContext(serial) {
            value = newValue
            subscribers.values.forEach { it.trySend(newValue) }
        }

    /** Replaces the value with [transform]'s result without notifying subscribers. */
    public suspend fun inout(transform: (Value) -> Value): Unit =
        withContext(serial) { value = transform(value) }

    /** The current value, then every value [set] after it. Subscribes immediately; collect it once. */
    public suspend fun stream(bufferingPolicy: BufferingPolicy = BufferingPolicy.Default): Flow<Value> {
        val channel = bufferingPolicy.channel<Value>()
        subscribing(channel) {
            withContext(serial) {
                channel.trySend(value)
                val id = ++count
                subscribers[id] = channel
                channel.invokeOnClose { scope.launch { subscribers.remove(id) } }
            }
        }
        return channel.consumeAsFlow()
    }
}
