# Meshlit build progress

30 November 2026. Meshlit is a client of HyperL. Meshlit owns user jobs, device approvals, Stop, workload contention and the final user-visible status. A selected HyperL provider owns its memory admission and numeric result. The recipe workbench has one execution call and no independent retry queue.

## Current implementation

| Work | Evidence |
| --- | --- |
| First recipe | Native preview and execution use the same graph traversal and JNI copy budget. Execution returns the admitted plan with its numeric output. The Android receipt includes the runtime revision and SHA-256 of the packaged library selected by the class loader. Cancellation and rejection follow the same operation gate as execution. |
| Independent installation | Android V1/V2, Studio and desktop clients expose a runtime manager. Install fetches the signed latest stable portable CPU release. The client checks its ABI, signature, binary, notices and numeric self-test before atomically replacing the active version. The Android build property `-Pmeshlit.bundleHyperL=false` omits the older JNI provider. It can be retained for offline-first deployments. |
| Offline rollback | One prior version and its notices are retained per client profile. Rollback verifies them, runs a self-test, and commits locally. A failed install leaves both versions available. The highest accepted release sequence survives rollback. In Chromium two distinct signed fixtures passed install, update, restart, offline rollback, offline execution and manual re-update. Invalid signatures, checksums, ABI and obsolete manifests were rejected. |
| Host workers | The pinned build emits a worker manifest. The host checks revision, ABI and bytes before launching a private executable copy. New pairings retain an advertised digest. Worker measurements now carry sample age and the coordinator charges round-trip time. Existing clients without age retain their original wall-clock observation and skew limits. A real loopback TLS capability query returned the built binary digest. A mismatched binary was rejected. |
| Local checkpoints | A local native model session runs against a private, content-addressed copy. Loading requires temporary storage for one extra model copy plus 64 MiB of reserve. Stopping clears the session copy. Checkpoint save and restore refer to the model and server identities captured at load. Model import during a live session and same-token restore on physical hardware are qualification gates. |
| Platform coverage | The experimental HarmonyOS client exposes the same manager in source. Its SDK, secure storage origin, WASM worker support and device behavior require qualification. |

## Build receipts

On an Android 14 x86_64 emulator, five native workbench tests and the portable manager test passed together. Weighted ReLU reported 65,880 admitted bytes, one completed result and [0, 6, 12]. Its runtime SHA-256 matched the library inside the tested APK. A separate download-only APK installed the production-key-signed local candidate through the actual WebView panel, verified its notices and returned the same values. The production channel now serves signed portable CPU 0.1.0, sequence 1. [Android receipt and APK digests](docs/architecture/evidence/android-hyperl-2026-11-30.json)

Both Android debug flavors assembled with their JNI provider omitted. APK inspection verified the manager is present and neither the portable binary nor the HyperL JNI library is packaged in that configuration. Both debug lint tasks passed for this build. The host JNI suite passed all 19 tests. Ten cluster negotiation tests and a model replacement test passed. The desktop Compose module compiled, and the primary Studio VSIX was assembled with the manager.

On this Intel host, native single-process generation and two local RPC workers produced the same 32-token output on a 491,400,032-byte model. Both worker buffers were populated. Readiness now waits for each actual loopback worker port before the placement trial. This receipt covers one host under concurrent build load. The streaming qualification below extends this earlier comparison. [Numeric receipt](docs/architecture/evidence/cpu-layer-placement-2026-11-30.json)

The streaming run used the same model and reference kernels, a freshly started process per route, and five sequential warm requests per route on an Intel Core i9-9880H running macOS 15.8.3. Every request matched the 64 reference token IDs and both worker buffers were populated. [Recorded samples, settings and executable hashes](docs/architecture/evidence/cpu-streaming-placement-2026-11-30.json) · [Reproduction command](companions/pipeline/README.md#measure-host-streaming-placement)

| One-host CPU route | Startup to first token | Median warm first token | Warm output tokens/s | Sampled peak summed RSS |
| --- | ---: | ---: | ---: | ---: |
| Local | 1.15 s | 65.3 ms | 28.2 | 532 MiB |
| Two loopback workers | 2.54 s | 83.8 ms | 24.2 | 560 MiB |

Both routes used two threads per native process and the local route ran first. Model hashing can warm the file cache. The memory sampler ran during generation and shared pages can be counted twice. Repeat on physical peers with the intended model and network before changing automatic placement.

The host fleet companion persisted one Meshlit job across a lost submit acknowledgment and client restarts, reconciled the same provider attempt, honored Stop and rejected a late successful result. A separately expired worker lease produced UNCERTAIN. These checks used a real mutually authenticated HyperL fleet service and durable databases. [Host job commands](companions/pipeline/README.md#recover-a-meshlit-job-on-a-hyperl-fleet)

Chromium verified the installed workbench recipe with edited inputs after a signing-key cutover and offline rollback to the older signing key. Studio packaging now pins the HyperL SDK model adapters by digest. The built VSIX, the offline snapshot and the SDK wheel contained identical adapter bytes and the component licence.

A Galaxy A20s and the Intel Mac ran real CPU layer splitting over a USB-forwarded worker. The 16-token reference and mixed run diverged at the eighth token on two trials. Each route repeated its own sequence. Interrupting the live phone worker after the first token prevented a completed response. The run recorded thermal status, battery voltage and available memory. The phone did not expose instantaneous current to this probe. The route remains experimental. [Physical trial](docs/architecture/evidence/galaxy-a20s-usb-placement-2026-11-30.json)

On the published Android preview, the bundled model generated 33 characters on both the Galaxy A20s and the Android 14 emulator. Both requested `dev.runanywhere.local`. The phone logged two telemetry POST attempts that failed DNS resolution. The tested asset is the README-linked Studio release. Its embedded app version is 2.0.48, build 48. [APK digest, signing certificate, traffic counters and scope](docs/architecture/evidence/preview-network-2026-11-30.json)

## Release and use

In Android, open Settings → HyperL, review the terms and open **Manage downloadable HyperL runtime**. In Studio, use **Meshlit: Manage HyperL runtime**. In desktop Compose, use the HyperL panel. Select **Install or update** to contact the public binary channel. **Roll back** becomes available after the second successful installation. Keep the same browser profile for desktop updates. Clearing client storage removes the installed runtimes and rollback history.

The first downloadable provider supports FP32 add, multiply, ReLU and ordered sum. The manager displays the installed version and its notices. Choose **Run installed HyperL** in the Android CPU workspace to execute the edited recipe with the installed provider and read the verified version and digest. The portable worker requires a 16 MiB linear-memory budget. The bundled native option and model inference have their own providers. A single HyperL release can serve multiple Meshlit releases that implement this ABI.

## Next qualification

Keep mixed-architecture automatic placement experimental while exact token parity fails. Measure a model that exceeds the coordinator’s capacity and collect energy with a device or meter that exposes current. Qualify any subsequent APK independently before making an offline-generation claim. Private CI runs read-only checks. The previous packaging, Pages and publication workflows are archived outside GitHub’s executable workflow directory.

[Ownership audit and acceptance criteria](docs/architecture/COMPUTE_OWNERSHIP.md) · [Binary channel](https://github.com/sabbirimon/hyperl-releases)
