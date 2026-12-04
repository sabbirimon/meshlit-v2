# Meshlit Studio

Run a local model on your phone, open a coding workspace on your desktop, or ask a connected provider to take a task. The chat composer brings the result back into the conversation. You choose the model, which tools it can use and which devices it can reach.

[Download Studio](#download-studio) · [First local chat](#first-local-chat) · [GUI guide](docs/GUI_WORKFLOWS.md) · [Build from source](#build-and-run) · [Feature map](FEATURE_MAP.md)

![General Chat in Meshlit Studio with the blue tree logo, model selector and message composer.](docs/desktop/evidence/studio-chat-home.png)

## Automaton in chat

Open **+ → Automaton** to inspect Conway plans and skills, run a Meshlit task or combine Conway plan validation with Meshlit compute. Desktop Hybrid runs can explain measured results using a selected local, cloud, paired or cluster-backed model. Open **Settings → Automaton** to choose the default mode and model destination. [Modes, original source and setup](companions/automaton/README.md)

## Start in General Chat

The private native Studio build uses the blue tree logo and opens the message composer on launch, including on a fresh profile. Type a draft immediately. **Choose your first model** opens optional setup. **Return to chat** keeps your draft. Choose **Open coding IDE** when you want a separate project window. From a source checkout with the native suite staged, run `scripts/launch-studio-dev.sh` for chat, or `scripts/launch-studio-dev.sh --workspace /path/to/project` for the IDE. [Native launch guide](docs/desktop/FULL_STUDIO.md) · [Shipped logo and chat baseline](docs/desktop/evidence/studio-chat-release-baseline.json) · [Installed Mac build checks](docs/desktop/evidence/private-mac-studio-acceptance.json)

| From the composer | What you can do |
| --- | --- |
| **+** | Expand message and attachment tools, creation and export, models and devices, or chat preferences. Each action shows its effect before you select it. |
| **Chat access** | Review automatic searches and named-model access for this chat. Under **Studio permissions**, inspect saved permissions for file reads, sharing with providers, voice and desktop app control. |
| **Chat access → Studio permissions → Find any Studio setting** | Search the five native Studio dashboards. Alternatively type `/settings microphone` in the composer. Select a result to review its control and current availability. |
| **Agent-assisted settings** | An agent with the Studio tools can call `meshlit_inspect_settings` to inspect groups and current permissions, then `meshlit_review_setting` to open a particular control. You apply the change in Studio. |

[See the permissions menu on a narrow screen](docs/desktop/evidence/studio-chat-permissions.png) · [See how chat requests reach a model or paired device](docs/assets/studio-chat-routes.svg)

## Pair a device or check for Studio updates

From **+ → Models and devices → Pair a device**, open **Invite a device** on the receiving Studio and **Join with an invitation** on the other device. The invitation expires in two minutes. The client pins the host's full key and the host owner reviews the request. Choose a saved peer to manage model sharing separately. [Pairing design and recovery](docs/architecture/DEVICE_PAIRING_V2.md)

Open **Chat access → Studio permissions → Meshlit updates** to check official release announcements and read the patch notes. On a desktop configured with a trusted patch signing key, Studio can stage an eligible patch for the next launch and roll it back. Private teams can distribute signed patches through a mounted private inbox. The default private build reads public announcements and keeps its private code. On Android, app updates are available from chat settings on supported sideload builds. Installing a newer APK requires a matching package, signing identity and a higher Android version code, followed by Android's installer confirmation. [Desktop patch qualification](docs/desktop/evidence/studio-private-patch-rollback.json) · [Android release check](docs/architecture/evidence/2026-12-03/android-app-release-check.json)

## Update the compute runtime

In General Chat open **+ → Models and devices → HyperL updates**. On Android open the HyperL runtime manager from the compute workbench. **Check for updates** reads the signed manifest. **Install or update** verifies the binary, notices, ABI and numerical self-test before activating it. Enable **Install signed updates automatically** to update while the manager or a supported workbench is active. The foreground check has a six-hour cooldown. **Roll back** works offline and holds the restored version until a newer eligible release or a manual reinstall. [Update behavior and recovery](docs/hyperl/PORTABLE_UPDATES.md)

## Run an offline sandbox task

From **+ → Create and export → Run a sandbox task**, or with `/sandbox`, count text, summarize numbers, or compare baseline and candidate predictions against the same labelled examples. In an experimental Android build, open **+ → Tools and workspaces → Task sandbox**. The fixed WebAssembly guest runs locally with no host imports. Studio agents can invoke the same tasks. [Inputs, isolation and the self-rewriting paper](docs/architecture/SANDBOX_TASKS.md) · [Measured token delays on the Mac/R7 cluster](docs/architecture/SANDBOX_TASKS.md#read-a-cluster-timing-trace)

## Android developer SDK

The private Maven artifact `com.meshlit:meshlit-sdk:0.1.0-alpha03` supports eight tensor recipes, approved direct and relay routes, and durable recovery of saved jobs. A separate sample built offline against the published artifact. The Galaxy A20s and AQUOS R7 each served as client, relay and terminal. Both recovered the same stored dot product of 16 after process restarts. [Integration guide](meshlit-sdk/README.md) · [Build hashes](docs/architecture/evidence/2026-12-03/sdk-alpha03-artifacts.json)

## Download Studio

For the public sandbox release, use [Studio 2.0.50 downloads and checksums](https://github.com/sabbirimon/meshlit/releases/tag/v2.0.50-studio.1). The public release contains the Android ARM64 preview and desktop VSIX. This repository tracks the private edition.

The public full desktop installers are **v2.0.49-studio.2**. The later **.5** release supplies the updated Studio extension, and **.4** supplies the Android preview. The private checkout descends from .5. Each release provides asset checksums. [Release notes and checksums](https://github.com/sabbirimon/meshlit/releases/tag/v2.0.49-studio.2)

| Platform | Download | Package |
| --- | --- | --- |
| Windows x64 | [Windows installer](https://github.com/sabbirimon/meshlit/releases/download/v2.0.49-studio.2/Meshlit-Studio-Windows-X64-Setup.exe) | Single setup executable |
| macOS | [Apple Silicon](https://github.com/sabbirimon/meshlit/releases/download/v2.0.49-studio.2/Meshlit-Studio-macOS-ARM64.tar.gz) · [Intel](https://github.com/sabbirimon/meshlit/releases/download/v2.0.49-studio.2/Meshlit-Studio-macOS-X64.tar.gz) | Extract the archive and open Meshlit.app |
| Linux x64 | [Linux archive](https://github.com/sabbirimon/meshlit/releases/download/v2.0.49-studio.2/Meshlit-Studio-Linux-X64.tar.gz) | Extract the directory and run Meshlit |
| Studio desktop extension | [Tree-logo Studio extension, .5](https://github.com/sabbirimon/meshlit/releases/tag/v2.0.49-studio.5) | Public VSIX update for the native Studio build |
| Android ARM64 | [Android APK](https://github.com/sabbirimon/meshlit/releases/download/v2.0.49-studio.4/Meshlit-Android-arm64-debug.apk) | Debug-signed preview for physical phones |

## First local chat

1. Open **Models** on Android or **Models & providers** in Studio. Select the bundled Qwen model and load it.
2. Open **Chat** and send a short prompt. The reply can show elapsed time, token count and decode speed when the engine reports them.
3. To try another model, open the Hugging Face catalog, select a repository and inspect the available files. Public, ungated downloads work as a guest. For a gated model, sign in and check access on the publisher’s model page.

## Choosing a compute route

| Scenario and problem | Where and how | What you get |
| --- | --- | --- |
| Compare a tiny packed checkpoint with its dense source before deploying it. | In desktop Studio Settings search for **HyperL LittleBit**. Enable it, select the Python interpreter with the private HyperL wheel installed and set a memory budget. Choose **LittleBit** or **LittleBit-2** initialization, then run **Meshlit: Convert Dense Layer on CPU**. | A new projection directory and a measured size and reconstruction error for the selected layer. Compare quality before selecting a rank. |
| Use a phone CPU and Mac GPU for one projection. | Set the projection route to **Android CPU + Metal**, enter the approved ADB serial, Android factor executable, Metal bridge and exact GPU name. Run **Meshlit: Run LittleBit Projection**, select the packed directory, layer and JSON input row. | The R7 computes the first factor. The Mac GPU consumes the intermediate activation. Selecting **CPU** runs the same artifact locally for comparison. [Build the two helpers](https://github.com/sabbirimon/HyperL-private/blob/main/docs/LITTLEBIT.md) |
| An Android app needs a result from a paired device across an intermittent link. | Enable HyperL recipes on the terminal, use **Find an approved relay destination** if needed, and save an SDK job ticket before submission. On reconnect, discover the same approved terminal and recover the ticket. | Eight recipes share one result protocol. The app can retrieve a committed result without repeating the calculation. [SDK and sample](meshlit-sdk/README.md) |
| Evaluate distributing a larger GGUF model across physical devices. | In Android **Settings → Sharding and workers** pair the workers and select **Reference CPU arithmetic** on compatible builds. Check capacity and load the chosen model from **Coordinate**. | The 1.5B qualification matched 16/16 local tokens across a Mac and R7. This route is useful for testing placement and capacity. [Test results and limits](docs/architecture/COMPUTE_ROUTES.md) |

In Studio run **Meshlit: Tune Packed Layer for Accuracy and Latency**. Select the dense weight, layer name, new output directory, and separate calibration and validation JSON files. Choose a third set for the final audit. Studio uses the rank candidates, relative error limit, bits-per-weight limit and memory budget in **Settings → HyperL LittleBit**.

### Choosing accuracy, size and speed

HyperL tuned one real SmolLM2-135M first-layer key projection using 256 token activations for calibration, 64 for selection and 128 independent rows for the final check. It tests rank, residual factors, joint alignment and fitted scales. It chooses the fastest measured candidate that satisfies the configured size and validation-error limits. If none qualifies, it leaves the dense source intact and creates no packed output.

| Candidate | Packed tensor bytes | Held-out relative output error | Median CPU time per row |
| --- | ---: | ---: | ---: |
| Rank 8, basic initialization | 4,512 | 70.47% | 1.95 ms |
| Rank 8, calibrated LittleBit‑2 | 4,512 | 29.44% | 2.10 ms |
| Selected rank 128, calibrated LittleBit‑2 | 16,416 | **16.20%** | 2.18 ms |

Choose the rank-eight calibrated option when storage is the constraint. The selected option met a 20% validation-error ceiling and a 1.5-bit budget and used 13.5× fewer tensor bytes than BF16. On the R7 and each Mac GPU, the selected checkpoint reproduced the packed CPU reference on four held-out inputs within **0.000003** maximum absolute error. The 128-row numbers measure a projection, while whole-model quality is measured separately. [Tuning and data splits](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-heldout-tuning.json) · [Tuned R7 and GPU receipts](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-tuned-r7-metal.json)

### Measured improvements

On one 192 × 576 BF16 SmolLM2 key projection, rank eight reduced weight storage from **221,184 bytes to 4,512 tensor bytes** (49.0× smaller, excluding the container header). LittleBit‑2 initialization reduced relative output error on one fixed input from **84.95% to 82.63%**. Error here is a vector norm ratio, not a percentage of incorrect predictions. A separate 40-call local CPU measurement of the same packed artifact reduced median projection time from **2.47 ms to 0.95 ms** by decoding rows in blocks. Generated-token throughput remains unmeasured for this configuration. [Accuracy and size](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-cpu-projection.json) · [Latency](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-cpu-timing.json)

On 256 fresh activations, relative output error for one SmolLM2-135M projection fell from 16.70% to 11.40% with the compact preset and 6.39% with the quality preset. On 407 held-out next-token targets in the full model, replacing that one projection raised agreement with the dense model from 389 to 402. The quality preset and dense model each predicted 105 reference tokens correctly. Perplexity was 77.96 and 77.95 respectively. Preparing the previous preset once reduced median CPU prompt latency from 304 ms to 261 ms on the test Mac. [Preset measurements](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-accuracy-presets.json) · [Text and timing measurements](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/littlebit-prepared-text-quality.json)

DeepInfer fits as an optional backend on a dedicated Linux host with supported NVIDIA SM100 or Ascend 950 hardware. HyperL can check checkpoint staging offline. Meshlit has no qualified DeepInfer execution route yet. [Requirements and preflight](https://github.com/sabbirimon/HyperL-private/blob/main/docs/DEEPINFER.md)


### Training and deployment

For a task such as summarizing repair notes, start with a local Transformers base model, its tokenizer and a private instruction dataset. In Meshlit, pair the training host in **Settings → SSH**, then set absolute Python, training companion and workspace paths in **Settings → Fine-tuning**. Prepare at least ten Alpaca JSONL rows with `instruction`, optional `input` and `output`. Keep a separate evaluation set. Run the host diagnostic, launch a LoRA or QLoRA job, and use its saved job ID to inspect the actual host result. Evaluate the adapter on held-out tasks before exporting for deployment. [Host setup and supported parameters](https://github.com/sabbirimon/meshlit-private/blob/main/companions/training/README.md)

For LittleBit-specific whole-model quantization-aware training, the research workflow uses a supported base model, a training corpus and a configured training host. The published training entry point is `main.py`. Set `--use_itq True` for LittleBit‑2, then evaluate the checkpoint and export its packed tensors. HyperL can inspect and run a selected compatible projection locally. The R7/Metal route executes forward projections. It has no model-wide backward pass, optimizer or distributed training implementation. [Upstream training and evaluation](https://github.com/SamsungLabs/LittleBit/tree/8d119d30b64c25f8750f82cceeb7bd0044221b78#train-a-model)

## What you can do

| From the workspace | Try it |
| --- | --- |
| **Chat and create** | Ask a local model a question, delegate a named task to a connected provider, or preview a returned attachment before saving it. [Composer guide](docs/GUI_WORKFLOWS.md) |
| **Choose a model** | Inspect architecture, quantization, file size and context when available. Import a local file or connect an existing LM Studio or Ollama server. [Desktop model management](docs/desktop/FULL_STUDIO.md#managing-models-in-native-studio) |
| **Pair a device** | Pair nearby devices or enter a Studio device ID through a configured internet relay. Compare identities and approve the request on the receiving desktop. [Android pairing and reconnect](docs/GUI_WORKFLOWS.md#pair-an-android-phone-with-studio-over-the-internet) |
| **Code on desktop** | Choose **Open coding IDE**, open a folder and use the integrated terminal. The bundled Zig toolchain includes C and C++ compiler drivers. [Native Studio guide](docs/desktop/FULL_STUDIO.md) |
| **Give an agent a tool** | Configure a tool or provider, grant access and inspect its result in chat. Permissions depend on the tool, actor and device. [Operating rules](docs/RULEBOOK.md) · [Client hub](docs/CLIENT_HUB.md) |

## On real devices

![One measured AQUOS R7 reply with Qwen2.5 0.5B Instruct Q4_K_M at 2,048 active context. It generated 73 output tokens at 20.0 decode tokens per second, taking 5.7 seconds overall.](docs/assets/aquos-chat-measurement.svg)

The AQUOS R7 had 12 GB of RAM and a Snapdragon 8 Gen 1. Decode speed measures output generation. Total elapsed time also includes work before the first token. Both numbers above describe the same reply. [Chat screenshot, model card and native runner measurements](docs/evidence/2026-11-24-aquos-r7/README.md)

On a Samsung Galaxy A20s, the phone paired with Studio on a Mac over LTE using the public relay and free WARP. After the app restarted, it verified the saved desktop identity. A separate desktop provider check returned a generated FLUX image to the chat preview. [Samsung reconnect capture](docs/evidence/2026-11-24-live-providers/samsung-relay-reconnected.png) · [Generated image](docs/evidence/2026-11-24-live-providers/flux-sailboat.webp)

## How the pieces connect

| Component | Implementation | Scope |
| --- | --- | --- |
| Android app | Kotlin, Jetpack Compose and native inference code | Phone UI, model management, permissions and device services. [Android and desktop parity](docs/ANDROID_DESKTOP_PARITY.md) |
| Native Studio | Rust launcher, VSCodium workbench, JavaScript extension and native llama.cpp server | Desktop chat, coding and local model serving. The desktop package runs without a JVM. [Migration details](docs/desktop/NATIVE_MIGRATION.md) |
| Layer placement | C admission kernel and optional Goose host experiment | Estimates how to distribute model layers across workers with different budgets. [Goose planner source](companions/pipeline/layer-placement.goose) · [Pipeline execution and recovery](docs/layer-pipeline-and-recovery.md) |
| HyperL™ | Separately licensed compute workbench and standalone engine | CPU recipes, native kernels and hardware experiments. [Meshlit integration](HYPERL.md) · [Standalone HyperL project](https://github.com/sabbirimon/HyperL) |

GitHub’s language chart counts source bytes on the default branch. The Android app and shared modules still account for much of Meshlit’s Kotlin. The Goose experiment is a single host-side planner. For clustering, device pairing establishes identity first. Running layers of an oversized model across multiple physical phones still requires a reproducible hardware demonstration. [Architecture](docs/architecture/current-state.md) · [Release evidence](docs/RELEASE_EVIDENCE.md)

## Build and run

Use **JDK 21**, Android SDK **37**, Python 3, Git and the checked-in Gradle wrapper.
The application requires Android 7/API 24 or later. Current APK targets are
ARM64 phones and x86_64 emulators; runtime support still depends on ABI, memory,
OS and available backends. Tool versions are pinned in
[libs.versions.toml](gradle/libs.versions.toml); do not downgrade them to match old guides.

```sh
git clone https://github.com/sabbirimon/meshlit.git
cd meshlit
# Configure JAVA_HOME and ANDROID_HOME for your installed JDK/SDK.
sdkmanager 'platforms;android-37.0' 'build-tools;37.0.0'
python3 scripts/prepare-bundled-model.py
./gradlew :app:assembleMeshlitV1Debug :app:assembleMeshlitV2Debug \
  --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process
```

The preparation script downloads the **real revision-pinned 491,400,032-byte GGUF**
and verifies size/hash. Model weights, APKs, credentials and build outputs are
excluded from Git. Review [model provenance](app/src/main/assets/models/README.md).
Fresh builds need network access for declared dependencies and the pinned asset.
Both flavors share the current main UI; some legacy tools remain.

```sh
adb install -r app/build/outputs/apk/meshlitV1/debug/app-meshlitV1-arm64-v8a-debug.apk
# Use the x86_64 APK instead for a matching emulator.
```

Open Models, confirm Bundled/Installed, load the starter and send a short prompt.
Grant optional permissions only for features you enable. Startup loading uses the
remembered installed model after SDK initialization and resource checks.

### Build experimental native layer workers

For native CPU checkpoints and pipeline execution, install CMake plus Android
NDK 28.2.13676358, then build the pinned optional source for each required ABI:

```sh
python3 scripts/sync-optional-sources.py runanywhere-llama
python3 scripts/build-pipeline-native.py --android --abi arm64-v8a \
  --ndk "$ANDROID_HOME/ndk/28.2.13676358" --jobs 2
# Repeat with --abi x86_64 for an emulator, then rebuild the APK.
```

CPU Android is the tested native path. Compiler switches for CUDA, ROCm, Metal,
Vulkan, OpenCL, SYCL, MUSA or CANN do not establish usable device acceleration.
Read [build instructions](AGENT_BUILD.md) and [host proof procedure](docs/layer-pipeline-and-recovery.md)
before treating an adapter or placement plan as execution evidence.

### Tests

```sh
./gradlew :core-observability:testDebugUnitTest :core-inference:testDebugUnitTest \
  :core-mcp:testDebugUnitTest :core-cloud-mcp:testDebugUnitTest \
  :app:testMeshlitV1DebugUnitTest :app:testMeshlitV2DebugUnitTest \
  :app:lintMeshlitV1Debug :app:lintMeshlitV2Debug
python3 scripts/validate-feature-map.py
python3 -m unittest discover -s companions/crawler/tests -v
```

## Auditing and privacy

Under **Settings → Audit and telemetry**, you can enable encrypted local history, set retention and export metadata to JSONL or CSV. Optional OpenTelemetry export sends metadata to a collector you configure. Meshlit audit collection and export default off. A development build of the RunAnywhere SDK separately attempted to reach its telemetry endpoint. Online providers and remote tools contact the destinations you select. [Audit setup](docs/AUDIT_TELEMETRY.md) · [Privacy policy](docs/PRIVACY_POLICY.md) · [Terms of use](docs/TERMS_OF_USE.md)

## Guides and contributions

- **Using Meshlit** — [Desktop and Android GUI walkthrough](docs/GUI_WORKFLOWS.md) · [User manual](docs/USER_MANUAL.md) · [Operating rules](docs/RULEBOOK.md)
- **Working on the source** — [Build guide](AGENT_BUILD.md) · [Contributor guide](CONTRIBUTING.md) · [Documentation index](docs/DOCUMENTATION_STATUS.md)
- **For AI coding agents and evaluators** — [Repository instructions](AGENTS.md) · [Machine-readable feature inventory](docs/feature-map.json) · [Discovery index](llms.txt)

To contribute a hardware result, include the device, build, model and quantization, active context, steps and observed outcome. Pairing records, chat timings and layer-execution results answer different questions. [Physical device test guide](docs/physical-device-test-guide.md)

## License and upstream credit

The new original portable runtime manager has [separate private terms](PRIVATE-LICENSE.md). Authorized Meshlit users may run it and install, update or roll back HyperL binaries. [Runtime manager and build progress](BUILD_PROGRESS.md)

Meshlit's previously published application source retains its existing [Apache-2.0 license](LICENSE).
The separate [core-hyperl](core-hyperl/LICENSE) alpha.6 module contains newly covered
HyperL Community and Enterprise licensed code, with earlier Apache grants preserved.
See [its scope and modifications](core-hyperl/MODIFICATIONS.md). Third-party
components keep their own licenses and notices. RunAnywhere, llama.cpp, Compose,
OpenTelemetry, JSch, CodeMirror and the optional Crawl4AI/Soup/OpenClaw integrations
are credited in their module/source documentation. Optional source revisions and
licenses are recorded in [sources.lock.json](vendored/sources.lock.json).
Stryker supplied product inspiration; GPL source/assets were not copied into this
Apache-2.0 implementation. No upstream project endorsement is implied.

Meshlit is a project by IMON. [Authors](AUTHORS.md) · [Notices and artwork credits](NOTICE)
