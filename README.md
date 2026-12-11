# AnySubscripts

Kotlin counterpart to [OptionalSubscripts](https://github.com/thousandyears/OptionalSubscripts): routed streams, batch updates and atomic transactions over `Any?` trees, built on coroutines.

[![Unit Tests](https://github.com/ghosalmartin/AnySubscripts/actions/workflows/gradle.yml/badge.svg)](https://github.com/ghosalmartin/AnySubscripts/actions/workflows/gradle.yml)

## Install

From a tagged commit via [JitPack](https://jitpack.io):

```kotlin
repositories { maven("https://jitpack.io") }
dependencies { implementation("com.github.ghosalmartin:AnySubscripts:<tag>") }
```

Or build it locally with `./gradlew publishToMavenLocal` and depend on `io.github.ghosalmartin:anysubscripts:0.1.0-SNAPSHOT`.

## Values

Values are immutable trees of `Map<String, Any?>`, `List<Any?>` and scalars. Writing through a route copies only the containers along it, so values can be shared and kept without copying. `any` is a mutable reference to one:

```kotlin
val o = any()

o["one"] = 1
o["one", 2] = 2                    // a key holding a non-list becomes a list
o["one"]                           // [null, null, 2]

o["one", 2] = mapOf("three" to 4)
o["one", 2, "three"]               // 4

o["one", 2] = null                 // emptied containers are removed all the way up
o()                                // null
```

A route is a list of `Location`s, keys and indices: `Route("way", "to", 1)`.

## Store

A `Store` holds one tree and streams any route of it. Every stream starts with the current value and then gets each change to that route, whether it was set there, above it or below it:

```kotlin
val store = Store()
val heart = Route("way", "to", "my", "heart")

store.set(heart, "?")

store.stream(heart)
    .onEach { if (it == "?") store.set(heart, "❤️") }
    .take(2)
    .toList()                      // ["?", "❤️"]

store.set(Route("way", "to"), mapOf("my" to mapOf("heart" to "💛")))
                                   // streams of `heart` get "💛"
```

Transactions apply every `set` inside them as one batch, once, at the end; if the block throws, none of them. They nest, and a `set` or `get` inside one runs straight away rather than deadlocking:

```kotlin
store.transaction {
    set(Route("x"), 1)
    set(Route("y"), 2)
    set(Route("x"), 3)
}                                  // streams of "x" get 3, and only 3
```

All of a store's state lives on a single serial lane (`limitedParallelism(1)`), so it is safe to use from any thread. Subscribers never block it: each stream buffers according to its `BufferingPolicy` (by default, only the newest value).

## Pond

A `Pond` serves routes from a `Geyser`, a source of whole documents ("gushes") such as a database or an API. The geyser says which document a route lives in, and streams each document:

```kotlin
class Documents : Geyser<String> {
    override fun stream(gush: String): Flow<Any?> = /* the document, and again on every change */
    override fun source(route: Route): Flow<Pair<String, Route>?> =
        flowOf(if (route.size < 2) null else route.take(2).joinToString("/") to route.take(2))
}

val pond = Pond(Documents())

pond.stream(Route("users", "42", "name"))
    .catch { /* the document failed */ }
    .collect { name -> }
```

Subscribers to the same document share one stream of it, which is cancelled when the last one leaves (or after `setCancellingGracePeriod`). The geyser can remap a route at any time, for example to another version, and subscribers follow. A failing document fails the streams that depend on it with its error, and `retry` starts it afresh.

## Also

- `DictionaryStore<Key, Value>`: per-key streams, batches and transactions over a map.
- `ValueStore<Value>`: a single value to read, set and stream.

## Testing

Every store takes a dispatcher. Pass a test dispatcher to make every interleaving deterministic:

```kotlin
@Test
fun example() = runTest {
    val store = Store(StandardTestDispatcher(testScheduler))
    // ...
    advanceUntilIdle()
}
```

The examples above are kept true by `ReadmeTest`.
