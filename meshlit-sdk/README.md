# Meshlit Android SDK alpha

The private Android library pairs an external app with a directly reachable Meshlit worker over pinned TLS. The operator starts the worker with **Allow paired clients to run HyperL weighted ReLU** and supplies the client with the displayed certificate fingerprint and session token. The worker needs the bundled native HyperL provider. A recipe grant expires when that worker stops. The SDK carries no model, HyperL runtime, repository credential or Android service.

## Build and consume

From the repository root, run the following commands. The first writes a private Maven repository under the local build directory. The sample is a separate Gradle build and resolves the versioned artifact from that repository.

```sh
./gradlew :meshlit-sdk:publishReleasePublicationToPrivateLocalRepository
./gradlew -p examples/android-sdk assembleDebug assembleDebugAndroidTest
```

Use `com.meshlit:meshlit-sdk:0.1.0-alpha01` from the private Maven repository in an Android app. Call the synchronous API on a background thread. Keep pairing tokens in private storage.

```kotlin
val worker = PairedWorker.pair(WorkerEndpoint(address, 50551, approvedFingerprint, privateToken))
val result = worker.weightedRelu(
    x = floatArrayOf(-1f, 2f, 3f),
    weights = floatArrayOf(2f, 3f, 4f),
    budgetBytes = 1L shl 20
) { jobId ->
    // The peer checked the request. Return false to cancel before native execution.
    true
}
```

Each call uses one authenticated socket and one job ID. The readiness callback runs before dispatch. HyperL admits the memory budget and computes the result on the worker. A completed result includes its values, provider identity and estimated bytes. The call returns a single outcome. Losing the connection after dispatch yields `Uncertain`. The client performs no automatic retry. The alpha accepts up to 256 pairs of finite FP32 values and a budget up to 16 MiB. It has no durable remote job journal or cancellation acknowledgment after native execution begins.

The model-layer relay handles the native model worker protocol. The SDK recipe uses a direct worker connection. For the two-device qualification, install the V2 debug app and its test APK on the worker and both sample APKs on the consumer. Then run `python3 scripts/qualify-android-sdk.py --consumer SERIAL --worker SERIAL --output receipt.json`. Pairing credentials never enter the receipt.
