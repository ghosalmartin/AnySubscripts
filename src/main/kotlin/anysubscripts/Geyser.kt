package anysubscripts

import kotlinx.coroutines.flow.Flow

public interface Geyser<GushID, Gushes : Flow<Any?>, GushToRouteMapping : Flow<Pair<GushID, Route>?>> {
    public suspend fun stream(gush: GushID): Gushes
    public suspend fun source(route: Route): GushToRouteMapping
}