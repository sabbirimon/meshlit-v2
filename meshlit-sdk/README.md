# Meshlit Android SDK

The private Android AAR `com.meshlit:meshlit-sdk:0.1.0-alpha03` runs bounded HyperL recipes through a direct or relayed worker and recovers receipts after reconnect. Meshlit owns authorization, route choice and client job identity. The selected terminal's native HyperL runtime owns memory admission and numerical execution.

## Build and pair

```sh
./gradlew :meshlit-sdk:publishReleasePublicationToPrivateLocalRepository
./gradlew -p examples/android-sdk assembleDebug assembleDebugAndroidTest
```

The independent sample resolves the versioned Maven artifact from `build/sdk-maven`. Copy that repository to another machine or app build and supply its absolute directory with `-PmeshlitSdkRepository=/path/to/sdk-maven`. Other Gradle apps can use that directory as a Maven repository and declare `implementation("com.meshlit:meshlit-sdk:0.1.0-alpha03")`. The AAR includes its terms and notice under `assets/meshlit-sdk/`. Android clients need `android.permission.INTERNET`. On the terminal phone, open **Settings → Sharding and workers → Host a worker**, enable **Allow paired clients to submit and recover HyperL recipes on this worker** and start the worker. It needs the installed JNI provider. On an optional relay, pair that terminal first, then choose **Find an approved relay destination** or select it by name. Share the current endpoint, certificate fingerprint and session token privately. Each hop terminates TLS and its operator can read the request. Stopping a worker or relay ends the session grant.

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
val jobs = RecipeJobs(context)
var after: java.util.UUID? = null
do {
    val page = jobs.reconcile(approvedEndpoints, limit = 16, after = after)
    for (item in page) {
        when (item) {
            is TicketStatus.NoRoute -> showMissingWorker(item.ticket)
            is TicketStatus.Observed -> when (val receipt = item.result) {
                is RecipeResult.Completed -> {
                    // Application-owned idempotent storage, keyed by ticket ID.
                    saveResult(item.ticket.id, receipt.values)
                    jobs.forget(item.ticket)
                }
                else -> showOutcome(item.ticket, receipt)
            }
        }
    }
    after = if (page.size == 16) page.last().ticket.id else null
} while (after != null)
```

The external sample lets the operator submit a job, re-enter current pairing details after restart and acknowledge displayed terminal receipts. Reconciliation discovers current approved routes once per page, matches the original terminal and runtime digest, and performs read-only lookups. An unreachable terminal leaves a ticket available for the next attempt. Page sizes range from 1 to 64.

The worker stores a claim before executing and a terminal receipt before acknowledging. Replaying a committed ticket with the same inputs returns the saved outcome. Reusing it for different work is rejected. A crash between claim and receipt leaves an uncertain outcome. Recovery never silently reruns that work. Client storage allows 4,096 unconsumed tickets. The worker journal admits 65,536 records and preserves prior receipts at capacity. The API has no after-dispatch cancellation guarantee.

[External sample](../examples/android-sdk) · [Three-process recovery test](../scripts/qualify-sdk-recovery.py)

## Physical qualification

The standalone sample built offline against a copy of the alpha03 Maven publication outside the Meshlit checkout. On December 3, 2026 the Samsung Galaxy A20s ran the client and relay, and the AQUOS R7 executed all eight recipes through its native CPU provider. After the client, relay and terminal restarted, fresh grants recovered the dot product of 16. A direct run returned `[0, 6, 12]` and admitted 65,880 bytes. The two phones then exchanged roles. The Samsung executed all eight recipes and the R7 recovered the previous dot product through a freshly paired relay. Both directions used pinned TLS over private USB ADB forwarding. Independent APK hashes matched the files installed on both phones. [Direct execution](../docs/architecture/evidence/2026-12-03/sdk-alpha03-physical-direct.json) · [Recovery](../docs/architecture/evidence/2026-12-03/sdk-alpha03-physical-recovery.json) · [Samsung execution](../docs/architecture/evidence/2026-12-03/sdk-alpha03-samsung-terminal-direct.json) · [R7 recovery](../docs/architecture/evidence/2026-12-03/sdk-alpha03-samsung-terminal-recovery.json) · [Publication and installed files](../docs/architecture/evidence/2026-12-03/sdk-alpha03-artifacts.json)
