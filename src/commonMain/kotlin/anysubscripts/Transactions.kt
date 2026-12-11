package anysubscripts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The transactions open on one store. Each lives in the coroutine context of the code that opened
 * it, so only writes made by that code, or by coroutines it starts, join it; two callers'
 * transactions never mix, even while both are suspended.
 */
internal class Transactions<Update> {

    private val key = object : CoroutineContext.Key<Open> {}

    inner class Open(val parent: Open?) : AbstractCoroutineContextElement(key) {
        val level: Int = (parent?.level ?: 0) + 1
        /** Only touched on the store's serial lane. */
        val updates = mutableListOf<Update>()
    }

    /** The transaction the calling coroutine is in, if any. */
    suspend fun current(): Open? = currentCoroutineContext()[key]

    /**
     * Runs [block] in a new transaction. If it returns, its updates join the enclosing transaction
     * or, for the outermost one, are passed to [commit] on [serial]. If it throws, they are dropped.
     */
    suspend fun run(serial: CoroutineDispatcher, block: suspend () -> Unit, commit: (List<Update>) -> Unit) {
        val parent = current()
        val open = Open(parent)
        withContext(open) { block() }
        withContext(serial) {
            if (parent != null) parent.updates += open.updates else commit(open.updates)
        }
    }
}
