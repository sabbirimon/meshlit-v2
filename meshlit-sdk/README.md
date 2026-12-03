# Meshlit Android SDK

The private Android AAR `com.meshlit:meshlit-sdk:0.1.0-alpha02` runs bounded HyperL recipes through a direct or relayed worker and recovers receipts after reconnect. Meshlit owns authorization, route choice and client job identity. The selected terminal's native HyperL runtime owns memory admission and numerical execution.

## Build and pair

```sh
./gradlew :meshlit-sdk:publishReleasePublicationToPrivateLocalRepository
./gradlew -p examples/android-sdk assembleDebug assembleDebugAndroidTest
```

The sample resolves the versioned Maven artifact from `build/sdk-maven`. On the terminal phone, open **Settings → Sharding and workers → Host a worker**, enable **Allow paired clients to submit and recover HyperL recipes on this worker** and start the worker. It needs the installed JNI provider. On an optional relay, pair that terminal first, then choose **Find an approved relay destination** or select it by name. Share the current endpoint, certificate fingerprint and session token privately. Each hop terminates TLS and its operator can read the request. Stopping a worker or relay ends the session grant.

## Discover, run and recover

Use the synchronous API on a background thread. Give discovery the endpoints the user has already approved. It queries their active routes, filters for recipe-capable workers, and prefers the shortest route to each terminal and binary identity. Routes can change between jobs. The caller selects the intended terminal. A new worker session needs a fresh grant.

```kotlin
val worker = PairedWorker.discover(approvedEndpoints).first { it.nodeId == approvedTerminalId }
val jobs = RecipeJobs(context)
val ticket = jobs.prepare(worker)
val result = worker.submit(ticket, Recipe.DOT, listOf(
    floatArrayOf(-1f, 2f, 3f), floatArrayOf(2f, 3f, 4f)
), budgetBytes = 1L shl 20)
```

The dot product above returns 16. Each input vector accepts 1–256 finite FP32 values. The per-request budget is 1 byte to 16 MiB. Recipes include add, multiply, ReLU, weighted ReLU, dot, ordered sum, positive sum and squared norm. An optional readiness callback may cancel before dispatch. The original weighted ReLU call also supports peers using protocol 1.

```kotlin
for (ticket in RecipeJobs(context).pending()) {
    val peer = PairedWorker.discover(approvedEndpoints).find {
        it.nodeId == ticket.nodeId && it.workerSha256 == ticket.workerSha256
    } ?: continue
    when (val result = peer.recover(ticket)) {
        is RecipeResult.Completed -> {
            // Commit the result to the application's own store using ticket.id.
            // Then call RecipeJobs(context).forget(ticket).
        }
        else -> { /* Surface the returned outcome to the caller. */ }
    }
}
```

The worker stores a claim before executing and a terminal receipt before acknowledging. Replaying a committed ticket with the same inputs returns the saved outcome. Reusing it for different work is rejected. A crash between claim and receipt leaves an uncertain outcome. Recovery never silently reruns that work. Client storage allows 4,096 unconsumed tickets. The worker journal admits 65,536 records and preserves prior receipts at capacity. The API has no after-dispatch cancellation guarantee.

[External sample](../examples/android-sdk) · [Three-process recovery test](../scripts/qualify-sdk-recovery.py)
