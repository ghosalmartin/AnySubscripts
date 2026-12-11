package anysubscripts

import kotlinx.coroutines.flow.Flow

/**
 * A source of whole documents ("gushes") that a [Pond] serves routes from.
 *
 * Errors thrown by either flow fail the subscribers they affect; see [Pond.stream].
 */
public interface Geyser<GushID> {

    /** The gush [gush], and again every time it changes. */
    public fun stream(gush: GushID): Flow<Any?>

    /**
     * Which gush [route] lives in, paired with the route of that gush's root, and again whenever
     * that changes; `null` if [route] has no source.
     */
    public fun source(route: Route): Flow<Pair<GushID, Route>?>
}
