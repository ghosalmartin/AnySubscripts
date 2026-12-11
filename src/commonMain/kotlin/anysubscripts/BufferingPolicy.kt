package anysubscripts

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer

/**
 * How many values a subscriber may fall behind by, and which ones are dropped when it does.
 * Sending under any policy never suspends, so a slow subscriber can never stall the store that
 * notifies it.
 */
public sealed interface BufferingPolicy {

    /** Keep every value. */
    public data object Unbounded : BufferingPolicy

    /** Keep the newest [limit] values, dropping the oldest. */
    public data class BufferingNewest(val limit: Int) : BufferingPolicy {
        init {
            require(limit > 0) { "limit must be positive" }
        }
    }

    /** Keep the oldest [limit] values, dropping the newest. */
    public data class BufferingOldest(val limit: Int) : BufferingPolicy {
        init {
            require(limit > 0) { "limit must be positive" }
        }
    }

    public companion object {
        /** Keep only the newest value. */
        public val Default: BufferingPolicy = BufferingNewest(1)
    }
}

internal fun <T> BufferingPolicy.channel(): Channel<T> =
    when (this) {
        BufferingPolicy.Unbounded -> Channel(Channel.UNLIMITED)
        is BufferingPolicy.BufferingNewest -> Channel(limit, BufferOverflow.DROP_OLDEST)
        is BufferingPolicy.BufferingOldest -> Channel(limit, BufferOverflow.DROP_LATEST)
    }

internal fun <T> Flow<T>.buffer(policy: BufferingPolicy): Flow<T> =
    when (policy) {
        BufferingPolicy.Unbounded -> buffer(Channel.UNLIMITED)
        is BufferingPolicy.BufferingNewest -> buffer(policy.limit, BufferOverflow.DROP_OLDEST)
        is BufferingPolicy.BufferingOldest -> buffer(policy.limit, BufferOverflow.DROP_LATEST)
    }

/**
 * Runs [register], which subscribes [channel], and closes [channel] if the caller is cancelled or
 * fails on the way, even after registering: a flow that never reaches the caller can never be
 * collected, so nothing else would close it.
 */
internal suspend inline fun subscribing(channel: SendChannel<*>, register: () -> Unit) {
    try {
        register()
    } catch (e: Throwable) {
        channel.close()
        throw e
    }
}
