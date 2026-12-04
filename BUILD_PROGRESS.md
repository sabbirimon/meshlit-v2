# Meshlit build progress

## Automaton in chat

Desktop Studio and the experimental Android app share a pinned Conway plan validator, skill parser and local sandbox recipes. The complete upstream source stays independently available. A Hybrid run measured three values with mean four and sent the measurements to a Qwen2.5-0.5B model. Two loopback CPU workers on the same Mac held model layers. The local run, parser, cancellable steps and checkpoint restore have focused tests. Live cloud billing, remote cluster placement and original daemon lifecycle are separate qualifications. [Current coverage and setup](companions/automaton/README.md) · [Integration design](docs/architecture/AUTOMATON_INTEGRATION.md)

## Private checkpoint for resuming development

Studio now runs text counts, numeric summaries and paired prediction scoring in fixed-memory WebAssembly workers. The packaged sandbox passed all three tasks in Node and Chromium, including cancellation and blocked external access. A real Mac/R7 trace produced median inter-token gaps of 911 ms locally and 1,096 ms across two workers. Both projects retain separate release channels. Studio also gained two-minute pairing invitations and signed patch staging with rollback. [Sandbox checks](docs/desktop/evidence/studio-task-sandbox.json) · [Mac/R7 trace results](docs/desktop/evidence/sandbox-mac-r7-token-gaps.json) · [Pairing](docs/architecture/DEVICE_PAIRING_V2.md) · [Patch qualification](docs/desktop/evidence/studio-private-patch-rollback.json)

The private SDK alpha03 passed four runs on the physical Galaxy A20s and AQUOS R7, including role reversal, durable recovery and all eight recipes. The tree logo and chat home match the public Studio baseline. Private development continues from its descendant, with chat-first startup, grouped controls and searchable settings. [SDK receipts](docs/architecture/evidence/2026-12-03/sdk-alpha03-artifacts.json) · [Shipped baseline](docs/desktop/evidence/studio-chat-release-baseline.json)

Whole-app Android lint completed for both final flavors with zero errors, 439 warnings and 19 hints each. [Lint and focused pairing checks](docs/architecture/evidence/2026-12-03/android-sdk-and-pairing-checks.json)

On the physical R7, both final Android flavors passed the offline sandbox calculation and chat permission checks. GitHub release discovery succeeded through an instrumented USB HTTPS tunnel after direct DNS failed. The Samsung paired with the Mac using a single-use invitation and reconnected with its saved key. [R7 application checks](docs/architecture/evidence/2026-12-03/android-final-ui-r7.json) · [Samsung pairing](docs/architecture/evidence/2026-12-03/studio-invite-v2-samsung.json)

On 256 fresh activations, relative output error for one SmolLM2-135M projection fell from 16.70% to 11.40% with the compact preset and 6.39% with the quality preset. On 407 held-out next-token targets in the full model, replacing that one projection raised agreement with the dense model from 389 to 402. The quality preset and dense model each predicted 105 reference tokens correctly. Perplexity was 77.96 and 77.95 respectively. Preparing the previous preset once reduced median CPU prompt latency from 304 ms to 261 ms on the test Mac. [Preset measurements](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-accuracy-presets.json) · [Text and timing measurements](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-prepared-text-quality.json)

DeepInfer fits as an optional backend on a dedicated Linux host with supported NVIDIA SM100 or Ascend 950 hardware. HyperL can check checkpoint staging offline. Meshlit has no qualified DeepInfer execution route yet. [Requirements and preflight](https://github.com/sabbirimon/HyperL-private/blob/main/docs/DEEPINFER.md)


30 November 2026. Meshlit is a client of HyperL. Meshlit owns user jobs, device approvals, Stop, workload contention and the final user-visible status. A selected HyperL provider owns its memory admission and numeric result. The recipe workbench has one execution call and no independent retry queue.

## 3 December 2026

The private SDK alpha02 adds eight recipes, discovery of approved direct and relay paths, persistent client tickets and terminal receipts. The mixed reference profile matched 16/16 tokens on a 1.5B model split between the Mac and R7. Studio exposes conversion, tuning on held-out activations, joint ITQ initialization, a memory budget and local CPU or Android CPU/Metal routes. A separate sample recovered a saved dot product of 16 across restarted worker and relay sessions. [SDK recovery](docs/architecture/evidence/2026-12-03/sdk-recovery.json) [Use cases](README.md#choosing-a-compute-route) · [Physical measurements](docs/architecture/evidence/2026-12-03/mac-r7-1p5b.json)

## 2 December 2026

The Intel Mac, physical AQUOS R7 and an x86-64 Android emulator matched 16/16 greedy tokens with the reference CPU profile. The emulator independently ran five native HyperL workbench tests. An installed Android compute relay reached an approved Mac worker and closed on revocation. [Measurements and reproduction](docs/architecture/COMPUTE_ROUTES.md)

The first private Android SDK alpha is available as `com.meshlit:meshlit-sdk:0.1.0-alpha01`. An external sample installed on the emulator used the published AAR to pair with the R7. Its worker called native HyperL, admitted 65,880 bytes and returned [0, 6, 12]. The sample also verified cancellation before dispatch, budget rejection and an uncertain outcome after losing the worker. The alpha supports one direct-worker recipe. [Consumer receipt](docs/architecture/evidence/2026-12-02/sdk-consumer.json) · [Build and use the SDK](meshlit-sdk/README.md)

Both Android debug flavors built and passed lint with warnings. The four core suites passed all 606 tests. Nine crawler tests, six Studio adapter tests and the portable native CPU contract also passed. A fresh host build of the CPU diagnostic reproduced every byte of the original 726-row host trace. [Regression counts](docs/architecture/evidence/2026-12-02/regressions.json) · [Numerical replay](docs/architecture/evidence/2026-12-02/reference-cpu-trace.json)

## Current implementation

| Work | Evidence |
| --- | --- |
| Native worker readiness | Replaced the fixed startup delay with a loopback protocol handshake and positive compute-device count. The A20s and R7 each passed installed startup and stop. [Device records](docs/evidence/2026-11-30-worker-readiness.json) · [Dukoi design review](docs/architecture/COMPUTE_OWNERSHIP.md#worker-readiness-and-the-dukoi-review) |
| First recipe | Native preview and execution use the same graph traversal and JNI copy budget. Execution returns the admitted plan with its numeric output. The Android receipt includes the runtime revision and SHA-256 of the packaged library selected by the class loader. Cancellation and rejection follow the same operation gate as execution. |
| Independent installation | Android V1/V2, Studio and desktop clients expose a runtime manager. Install fetches the signed latest stable portable CPU release. The client checks its ABI, signature, binary, notices and numeric self-test before atomically replacing the active version. The Android build property `-Pmeshlit.bundleHyperL=false` omits the older JNI provider. It can be retained for offline-first deployments. |
| Offline rollback | One prior version and its notices are retained per client profile. Rollback verifies them, runs a self-test, and commits locally. A failed install leaves both versions available. The highest accepted release sequence survives rollback. In Chromium two distinct signed fixtures passed install, update, restart, offline rollback, offline execution and manual re-update. Invalid signatures, checksums, ABI and obsolete manifests were rejected. |
| Host workers | The pinned build emits a worker manifest. The host checks revision, ABI and bytes before launching a private executable copy. New pairings retain an advertised digest. Worker measurements now carry sample age and the coordinator charges round-trip time. Existing clients without age retain their original wall-clock observation and skew limits. A real loopback TLS capability query returned the built binary digest. A mismatched binary was rejected. |
| Local checkpoints | A local native model session runs against a private, content-addressed copy. Loading requires temporary storage for one extra model copy plus 64 MiB of reserve. Stopping clears the session copy. Checkpoint save and restore refer to the model and server identities captured at load. The Galaxy A20s kept the original identity through a live model replacement and reproduced the same next token from an encrypted checkpoint. |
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

The private Android V1 client on the Galaxy A20s installed the staged public signed release, returned [0, 12, 30] for edited inputs and rejected a 1,024-byte budget. On a separate test origin, the same Android WebView updated across two ephemeral signing keys and executed after an offline rollback with zero fetch attempts. Its native model test independently restored all 18 saved tokens. It rejected a replacement model, a different context size and corrupted ciphertext. [Client and checkpoint receipt](docs/architecture/evidence/galaxy-a20s-client-2026-11-30.json)

For the 491 MB model the A20s refused local coordinator layers under its measured headroom. As coordinator with two capped workers on one Mac, it admitted the model over pinned TLS, completed one request and revoked a worker after the first token of a second. The second request could not succeed, and the model unloaded.

On the published Android preview, the bundled model generated 33 characters on both the Galaxy A20s and the Android 14 emulator. Both requested `dev.runanywhere.local`. The phone logged two telemetry POST attempts that failed DNS resolution. The tested asset is the README-linked Studio release. Its embedded app version is 2.0.48, build 48. [APK digest, signing certificate, traffic counters and scope](docs/architecture/evidence/preview-network-2026-11-30.json)

## Mac, AQUOS R7 and Galaxy A20s cluster

The Intel Mac coordinated both ARM64 phone workers over USB. The table shows measured CPU placement for the same 491,400,032-byte model and 16-token prompt. Each trial included two warm requests and a separate interrupted generation.

| First worker | Second worker | Model buffers, first / second | Local / split warm tokens per second | First differing token | Interruption result |
| --- | --- | --- | --- | --- | --- |
| AQUOS R7 | Galaxy A20s | 129.37 / 244.33 MiB | 34.8 / 2.5 | 8 | Stopping Galaxy A20s after token one prevented completion. [Receipt](docs/architecture/evidence/mac-r7-a20s-cluster-2026-11-30.json) |
| Galaxy A20s | AQUOS R7 | 129.37 / 244.33 MiB | 33.3 / 2.5 | 8 | Stopping AQUOS R7 after token one prevented completion. [Receipt](docs/architecture/evidence/mac-a20s-r7-cluster-2026-11-30.json) |

Both phone orders selected token 13 at position eight. The Mac selected token 879. The receipts retain the top three token scores, model and executable digests, assigned layers, streaming timing and each phone’s battery and memory readings. The test qualifies placement and worker-loss detection. Exact-output parity failed. USB charge counters cover net battery flow. The trials did not measure wall power or establish an oversized-model capacity limit.

On a single local CPU process, both ARM64 phones selected token 13 at position eight and the Intel Mac selected 879. Each phone reproduced the same top-three log probabilities as the two-phone cluster. With the same seven completion tokens supplied as input, the phones again selected 13 and the Mac selected 879. The difference already exists in the native local CPU paths. Identifying the first differing kernel requires a numerical reference trace. [Local CPU replay](docs/architecture/evidence/token-eight-local-cpu-2026-11-30.json)

## Release and use

In Android, open Settings → HyperL, review the terms and open **Manage downloadable HyperL runtime**. In Studio, use **Meshlit: Manage HyperL runtime**. In desktop Compose, use the HyperL panel. Select **Install or update** to contact the public binary channel. **Roll back** becomes available after the second successful installation. Keep the same browser profile for desktop updates. Clearing client storage removes the installed runtimes and rollback history.

The first downloadable provider supports FP32 add, multiply, ReLU and ordered sum. The manager displays the installed version and its notices. Choose **Run installed HyperL** in the Android CPU workspace to execute the edited recipe with the installed provider and read the verified version and digest. The portable worker requires a 16 MiB linear-memory budget. The bundled native option and model inference have their own providers. A single HyperL release can serve multiple Meshlit releases that implement this ABI.

## Compute screens

Open **Settings → Sharding and workers**. **Coordinate** lists the active group and its approved workers, explains the minimum worker count for the chosen placement, and loads a selected model. **Host a worker** starts the local listener and shows its private pairing controls. The header reports the current role. While a cluster is running, Stop remains available on either tab. [AQUOS R7 coordinator screen](docs/architecture/evidence/compute-ui/r7-coordinate.png)

The HyperL runtime manager shows the installed version and the version available for offline restore. Install and restore results appear alongside the release controls. Program output appears below the editor. The native Android workbench also places its result directly after the CPU controls. [Compact runtime manager](docs/architecture/evidence/compute-ui/runtime-compact.png) · [Dark runtime manager](docs/architecture/evidence/compute-ui/runtime-dark.png)

## Next qualification

Keep automatic mixed-architecture placement experimental. The reference profile matched this 16-token fixture at lower throughput. The optimized profile still diverged. Repeat on additional models, prompts and two physical workers before changing placement defaults. Measure a model that exceeds the coordinator’s capacity and collect energy with a device or meter that exposes current. Qualify any subsequent APK independently before making an offline-generation claim. Private CI runs read-only checks. The previous packaging, Pages and publication workflows are archived outside GitHub’s executable workflow directory.

[Ownership audit and acceptance criteria](docs/architecture/COMPUTE_OWNERSHIP.md) · [Binary channel](https://github.com/sabbirimon/hyperl-releases)
