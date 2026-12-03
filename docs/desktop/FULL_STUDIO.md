# Meshlit Native Studio

Studio uses a blue branching icon with a circular rim joined to the trunk at its base for its launcher, running app and Windows installer. Artwork credits are in [NOTICE](../../NOTICE).

Extract the complete directory. Run Meshlit.exe on Windows, Meshlit on Linux, or Meshlit.app on macOS. Keep the editor, models, inference and toolchain folders beside the launcher. First launch installs the bundled Meshlit extension into a dedicated local editor profile. General Chat opens in an empty window. Choose **Open coding IDE** to open a project in a separate window. Open a terminal with **Terminal → New Terminal**. The bundled Zig toolchain supplies the C and C++ drivers. Try `zig version`, `zig cc hello.c -o hello` or `zig c++ hello.cpp -o hello`.

The Rust launcher and bundled VSCodium workbench run without Java. The native llama.cpp server starts on demand for the included Qwen model. Models & connections can select an Ollama, LM Studio or another compatible server. Tokens are stored with the editor's secret storage. The inference service binds to loopback with a per-process API key. Chats in this edition are held in memory.

STUDIO-CONTENTS.json lists installed model-free bytes and upstream hashes. Release qualification checks for JVM executables, libraries, modules and JARs. It runs the packaged extension, generates a local reply and compiles and executes C in the editor terminal. Earlier Compose installers and the Android Kotlin application are separate distributions. Advanced legacy management features have separate porting and qualification work.

For a source checkout, stage the native suite in `dist/Meshlit-Studio` and run `scripts/launch-studio-dev.sh` to open General Chat. Use `--workspace /absolute/project` for the IDE. Use `--suite /absolute/Meshlit-Studio` or set `MESHLIT_STUDIO_SUITE` to select another extracted native build. Windows users can invoke the same development launcher with `python scripts/launch-studio.py`.

## Model discovery and device pairing on the preview branch

**Find a model** shows search results by publisher on the left and details for the selected repository on the right. The detail view lists reported architecture, parameter count and task when the repository supplies them. The GGUF variant selector shows the download size. Sort by relevance, likes, downloads or update date. The RAM filter uses an estimate and can be cleared to inspect larger files.

Open **Devices → Invite a device** on the receiving Studio. Share the two-minute invitation privately. On the joining Studio choose **Join with an invitation** and confirm the host identity. The host owner approves the joining device and selects any models to share. [Device pairing and recovery](../architecture/DEVICE_PAIRING_V2.md)

## Voice and vision in the native workbench

Open **Management → Voice and vision** for the OpenLive companion settings and speech previews. Microphone and speech actions use Studio's permission checks. Managed companion startup requires a configured local runtime on macOS or Linux. Windows dictation remains available separately from General Chat.

## Ubuntu installation

On Ubuntu systems that restrict unprivileged user namespaces, install the verified suite in the administrator-owned path used by its Chromium sandbox profile. From the parent of the extracted directory, for a fresh installation:

```sh
sudo test ! -e /opt/meshlit-studio && sudo cp -R Meshlit-Studio /opt/meshlit-studio
sudo chown -R root:root /opt/meshlit-studio
sudo install -m 0644 /opt/meshlit-studio/meshlit-studio.apparmor /etc/apparmor.d/meshlit-studio
sudo apparmor_parser -r /etc/apparmor.d/meshlit-studio
/opt/meshlit-studio/Meshlit
```

The included policy is scoped to the editor in that installation. [Ubuntu user namespace guidance](https://documentation.ubuntu.com/release-notes/24.04/)

## Processor qualification plan

| Resource | Measurement and acceptance |
| --- | --- |
| CPU | Select a conservative native build by architecture. Gate x86 AVX2 on FMA, F16C and operating-system register support. Compare ARM dot-product and baseline builds on real ARM devices before enabling automatic selection. Check the same model and output with a fixed seed. |
| Memory and topology | Account for resident weights, KV cache, staging buffers and the OS reserve. Compare local SSD load, warm RAM reuse and cross-NUMA transfers. Record peak resident memory and reject placements above the configured budget. |
| Accelerators | Probe the specific adapter and validate a real dispatch before routing work. Measure prefill and decode separately with matched context, quantization and batch size. Record p50/p95 time to first token, sustained tokens/second and power or thermal throttling where available. |
| Paired devices | Measure wired and wireless latency and throughput before admitting remote layers. Test interrupted links and lost leases on two physical hosts. Keep explicit limits for memory, threads and devices, and record the selected placement. |

## Devices, app control and model management

Open **Devices → Saved devices** to review a paired identity, select models to share, or forget the device. The compatibility section offers identity-only links for older installations. Verify the fingerprint with the owner. App control requires separate approval. Direct connections need a routable LAN or private VPN address.

**Control an app** or `/control` opens a local accessibility review. Choose an app, choose an observed button or editable field, inspect the action, then allow it once. macOS uses the existing Meshlit Accessibility helper with an OS permission prompt. Windows supports accessible controls in Notepad, WordPad and Paint through UI Automation. Linux supports selected AT-SPI editors including gedit, GNOME Text Editor, Kate and Mousepad. Linux requires Python 3 with PyGObject and the Atspi 2.0 typelib. Some compositors and editors expose fewer controls. On Android, open Settings → Android automation in the full application and select an allowed app. Android Core candidates exclude the accessibility service. Desktop app observations stay local in this flow.

**Models & connections** registers existing single-file GGUFs in place, checks their SHA-256 on load, lists models from an authenticated provider, and lets you switch or remove saved registrations. Provider keys use the host secret store. Switching models clears the current conversation. **Output guardrails** switches recognition of email addresses and common API token patterns on or off for displayed replies. Other sensitive text may remain visible. Model capabilities and provider policies still apply.

## Managing models in native Studio

Open **Models & connections** from General chat. **Import model file** registers an artifact in place. Use **Import model folder** for checkpoints with a tokenizer, shards or runtime configuration. GGUF files use the bundled engine. Other entries show the container, declared quantization, evidence for detection and available runtime. Choose **Select** on an eligible package and point Studio at the Python executable for a trusted, installed runtime. Studio probes the environment before switching. A format listed without Select can be inspected. To use a model already deployed on a server, connect in Provider connections and choose its advertised model ID. **Discover models** searches Hugging Face after you enter a query, shows available single-file quantizations and sizes, and asks before downloading. Studio pins the repository revision, checks the download size and SHA-256, and keeps successful downloads in Studio storage. Forgetting a registration leaves its model file on disk.

Under **Provider connections**, choose Ollama, LM Studio or another OpenAI-compatible endpoint, then select a model returned by its inventory. Start the vendor server first. Select a saved route to start a fresh chat on that model. Keys use the editor's secret storage.

Select a local model and use **Load selected model** to start the bundled CPU server. **Copy endpoint** and **Copy API key** supply credentials for a loopback API client. **Unload** stops the server. Pair devices from this dashboard or type `/pair` in chat. A verified device identity and authorization for app control are separate settings. Open the coding IDE from General chat when you need a project window.

The workflow follows model import, selection, loading and local serving in [LM Studio's model guide](https://lmstudio.ai/docs/cli/local-models/import) and [developer server guide](https://lmstudio.ai/docs/developer/core/server). CUDA migration and accelerator qualification belong to [HyperL](https://github.com/sabbirimon/HyperL/tree/feature/native-mlir-engine/docs/CUDA_MIGRATION.md).

The offline acceptance test opens an Extension Development Host with a disposable profile and in-memory secret storage. On macOS the test uses Chromium’s mock Keychain. A normal Studio session uses the OS credential store for saved provider keys and pairing identity.

## The default Studio window

On a fresh profile the composer opens immediately. Start typing or select **Choose your first model**. **Return to chat** preserves your draft. The coding IDE opens only on a workspace request. Open **Chat access → Studio permissions → Find any Studio setting**, or type `/settings` followed by a search term. Opening a matched control lets you review its current state. An agent can use the same catalog and request a specific control for your review. Use **+ → Models and devices → HyperL updates** for signed runtime checks and offline rollback.

Launch **Meshlit** with no arguments to open **General chat**. The welcome screen has a message composer, a model selector and a navigation rail for models, devices, app control and settings. Recent chats are available within this running session and model route. Switching provider clears the previous conversations from that route.

Choose **Open coding IDE** and select a folder to open a separate project window with Explorer, editor tabs and a terminal. The Home window stays available. Home opens as an empty window. The launcher supplies its packaged toolchain environment directly at startup. Project trust applies when you choose a project. Home and the project IDE share the bundled workbench runtime and use separate window layouts. This restores the CS-01 window contract in the older Studio design (archived).

The package check launches Home first and requires a visible, initialized chat view with zero project folders. A second isolated test opens the IDE and compiles a C program. An **Extension Development Host** title and a workspace containing `hello.c` identify that test.

## Studio menu, Tools and Management

Use the **Meshlit** menu on Windows and Linux or **Studio** on macOS or the **Management** and **Tools** entries in the chat rail. **Settings** is at the top right of General Chat. On macOS, **Meshlit → Meshlit Settings…** opens the same controls. The distributed workbench is a Meshlit-branded derivative of the pinned VSCodium release. On macOS, launch **Meshlit.app** from the extracted suite. Keep its adjacent editor, inference and toolchain directories together. The build renames the Electron helpers to match the Meshlit application identity, signs the helper bundles and the outer workbench, and checks the signatures. The macOS development package is ad-hoc signed. Its launch test opens General Chat with workspace trust enabled and checks the running Studio identity.

Management covers model registrations, local serving, CPU policy, verified devices, SSH profiles, MCP server configuration, reply filtering and host resources. Tools includes local app control and Stop, the bundled compiler check, component inventory, registered model tools and project memory. Project memory requires a trusted project window. Some legacy bot, voice, team and gateway pages depend on their separate runtime and remain outside this native package.

## General Chat on the development branch

Use **Back** to return from model management, permissions or tools. Open a project with **Open coding IDE** for editor menus and terminals. Chat shows elapsed time during local verification, loading and generation. A failed request restores the draft for retry. Timings show decode speed when the runtime reports it, end-to-end throughput when only a token count is available, or elapsed seconds otherwise.

**Attach file or image** adds one UTF-8 text file up to 32 KiB or PNG, JPEG or WebP up to 4 MiB. Preview the filename in the composer and click it to remove it. Sending an attachment to a provider asks for confirmation naming the destination. Images require a vision-capable provider. **Internet search** offers Wikipedia results with source links in the draft, or opens a DuckDuckGo query in your browser. **Voice** uses Windows speech recognition with microphone permission and requires a locally installed speech language. Other systems can use system dictation. Replies support Copy, Reply, Save and local read-aloud with Stop. Linux read-aloud uses an installed Speech Dispatcher client. Open **Permissions** to allow or block internet search, voice input, file reads, provider attachment sharing and read-aloud. Studio saves each choice across restarts. Device pairing, app control and the reply filter have their own controls.

Optional local workers are Transformers with SafeTensors, ONNX Runtime GenAI, OpenVINO GenAI and MLX-LM. Provide a trusted model folder and an environment with the corresponding libraries. The current worker loads the model per request. Raw arrays, pickle checkpoints and compiled binaries require the architecture, tokenizer and matching runtime shown in the catalog. Model format milestones (archived)

The Windows build workflow produces a per-user Setup.exe alongside the portable ZIP and exercises installation, General Chat startup and uninstall. Check the asset list for the particular release you download.

On the development branch, first launch offers the bundled offline model, provider connection and model library. Open Settings → Welcome and setup to view it again. The library search filters entries by name or displayed format/runtime. **Selected model reply settings** saves the output token limit and, for GGUF or provider routes, temperature per model. Optional Python workers retain their own sampling behavior.

## Studio 2.0.49 device and model preview

Enable device networking in **Devices** on both computers. Issue and accept an invitation, or explicitly open **Accept nearby or older clients** for an older peer. The receiving user approves the requesting computer. Both peers retain the Studio identity key. Select the saved peer and choose **Share models** to authorize specific bundled or imported GGUF models for that computer. On the other device choose **Use a shared model**. Device networking is opt-in. Owners can stop sharing and forget a device. Previously saved link identities remain available.

The private [Studio relay](../../companions/studio-relay/README.md) supports outbound connections on separate networks. Studio first uses a fresh LAN advertisement when available. Relay traffic carries the same key-pinned mutual TLS session. A relay deployment and access token are required for internet use.

The Mac and Windows HP exchanged signed identities in both installed Studio profiles on November 24. A subsequent test of the new transport found the HP through LAN discovery, listed the explicitly shared bundled Qwen model, and streamed its answer to the Mac over direct Wi-Fi. This test used temporary identities and the packaged Windows Electron executable. The HP runtime reported 10 completion tokens across nine text updates. Remote inference runs on the host that owns the selected model.

New profiles open General Chat. **Choose your first model** opens setup, which recommends a model based on available RAM and offers optional startup settings. Model management includes on-demand loading, idle unload, and model server activity. Startup at login is opt-in and uses the current user's launch or startup directory. The bundled inference engine runs on CPU. The discovery view links to the publisher's model card and shows declared capabilities when available.

## November 24 qualification and chat changes

On the physical Samsung SM-A207F, a test client reached the private Studio relay over LTE with Wi-Fi disabled. The Mac and HP each hosted the bundled Qwen. The phone paired by device ID, listed the shared model and received the correct sum of four and three from each host in nine text updates and ten reported completion tokens. The HP connected outbound to the relay on the Mac. Neither ADB forwarding nor ADB reverse carried model traffic. The test used temporary identities, mutual TLS and a private VPN. The separately installed Android 2.0.48 full application launched its own General Chat. Its Android pairing protocol has separate compatibility requirements.

In desktop General Chat, your messages appear in right-aligned bubbles. Meshlit replies on the left with the model name. The composer includes an add menu, chat access, model selector, microphone and send or stop control. Open chat access to inspect actions available under your permissions. The local model indicator tracks loading, readiness and unload. For a remote provider, Studio shows the selected model and host. The model receives chat messages and user-approved attachments. Search, dictation and other composer actions are user-operated.

General Chat opens with Meshlit, Terminal and Help on Windows and Linux. Open **Meshlit → New Terminal** to start the bundled terminal from Home. A project IDE window keeps the editor menus. The standard macOS application menu comes first, followed by Studio. Use the sidebar toggle to keep the tool icons visible or expand their labels and recent chats. Studio remembers the sidebar setting on this device.

Use **Like reply** or **Dislike reply** below a completed answer. Click the active thumb again to remove the rating. **Reply preference…** lets you tell the bundled local model and locally imported GGUF models how you prefer them to respond. Studio saves the preference on this device and applies it to future requests. Clear the preference to remove it. Votes record feedback separately from this instruction.

Open **Models & providers** or the composer model picker and choose **Import from Hugging Face** to search by name or paste a public repository URL. Select a single-file GGUF variant and review its size before downloading. **Import from LM Studio or Bionic** lists compatible GGUFs in the local LM Studio models directory. Choose **Choose library folder…** for a custom Bionic or LM Studio library. Studio verifies and registers the selected file in place.

The composer model name opens the two-pane model picker directly. Studio picks and public Hugging Face search work without an account. Open the sort menu for ranking and device-fit controls. Model cards show live repository counts, variant sizes, runtime information and a pinned publisher README. **My models** selects a registered local or remote route. **Models & providers → Model Server** shows the running local model, endpoints, logs and Server Settings. A port of 0 lets the OS choose an available local port.

## Tune a packed HyperL layer from Studio

In desktop Settings, search for **HyperL LittleBit**, enable it and enter the absolute path of the Python interpreter containing the private HyperL wheel and NumPy. Set **Memory MiB** to 192 to replay the SmolLM2-135M first key-projection example. The memory limit applies to the chosen layer and its tuning workspace.

| Tuning preset | Candidate ranks | Maximum validation error | Maximum stored bits per weight |
| --- | --- | ---: | ---: |
| Compact | 64, 128, 160 | 15% | 1.5 |
| Quality | 128, 192 | 10% | 4.0 |
| Custom (default) | Set in Settings | Set in Settings | Set in Settings |

Compact and Quality ask HyperL to select the most accurate eligible candidate. Custom also supports selecting the fastest eligible candidate. Each rank must fit both dimensions of the dense layer. For smaller layers select Custom and lower the ranks. These settings are local to the desktop profile.

1. Open the Command Palette and run **Meshlit: Tune Packed Layer for Accuracy and Latency** (search for “tune”). Choose a dense SafeTensors file, enter the layer name and select a new output directory. The example layer is `model.layers.0.self_attn.k_proj`.
2. Supply separate JSON matrices of calibration and validation activations. Choose **Check a third held-out set** and supply disjoint audit rows to test the winner. The JSON document shows each candidate, error, storage and the final decision. HyperL creates the packed directory when the winner passes.
3. Run **Meshlit: Run LittleBit Projection** and select the output directory and layer. The CPU route accepts one JSON vector or a rectangular matrix of vectors. Each output row corresponds to one input row.
4. For a fixed-rank comparison, **Meshlit: Convert Dense Layer on CPU** creates a second packed directory and reports weight reconstruction error. The LittleBit-2 initialization setting enables 20 ITQ iterations for this conversion.

Studio invokes the installed HyperL runtime for tuning, memory admission and projection. A projection's error compares floating-point output vectors. Whole-model next-token quality requires a language-model evaluation against the same dense model and tokenizer.

### Reproduce the installed-extension test

Prepare the SmolLM2-135M activation fixture with the private HyperL repository's `benchmarks/qualify_littlebit_accuracy.py`. Install the HyperL wheel and NumPy in a dedicated interpreter. From the Meshlit checkout run the following command with local paths. The test packages the VSIX, installs it into an isolated editor profile, then supplies file-picker answers to the real registered commands. The JSON receipt records the editor version, wheel and extension digests, both preset decisions and vector-versus-batch agreement.

```sh
python3 scripts/qualify-studio-littlebit.py \
  --code-cli /path/to/editor/bin/codium --editor /path/to/editor/executable \
  --python /path/to/venv/bin/python --wheel /path/to/hyperl.whl \
  --fixture /path/to/accuracy-v3 --output build/studio-qualification
```

Pass `--vsix /path/to/meshlit-native.vsix` to qualify an already staged archive.

On the Intel Mac, the installed VSIX reproduced both standalone HyperL checkpoint digests from 768 fit, 128 selection and 256 audit rows. Compact used 1.428 bits per weight with 11.40% audit output error. Quality used 3.338 bits per weight with 6.39% error. A two-row CPU projection agreed with two single-row calls to within 0.000000954. These figures cover the first key projection of SmolLM2-135M. [Installed extension receipt](evidence/studio-littlebit-vsix.json)

## Update or roll back the Meshlit Studio interface

Open **Meshlit Studio updates** in Settings. **Check official releases** shows eligible desktop release information. A private build without an operator-configured signer and inbox can read public release notes. It keeps its private interface. Android APK announcements and full native-suite archives do not qualify as interface patches.

On a configured private build, **Check private patch inbox** checks an approved local directory or mounted private share. **Stage patch** verifies and stores the VSIX in the native Studio profile. Fully quit all Studio windows and reopen the suite to activate it. Turn on **Enable automatic patch staging** to perform that check during future launches. It starts disabled. The private inbox path works offline, including installation and rollback. Public release notes remain a separate optional network action.

**Roll back the Studio interface** selects the previous retained VSIX for the next full launch and places further updates on hold. If the interface cannot open, run the native launcher executable with `--rollback-update`. **Resume future Studio patches** permits a newer signed sequence. A failed candidate installation restores the previous verified interface when available. Each full suite has a separate patch history keyed by its bundled VSIX digest. The UI patch changes no native executable, Android application, model or HyperL runtime.

### Configure a signing channel for a private build

The operator builds the native suite with `scripts/package-studio-suite.py --studio-update-policy /path/to/policy.json` along with the existing packaging arguments. The native distribution contains a copy of that policy and its verification helper beside the VSIX. The public key belongs to the operator. Generate and retain the private Ed25519 key outside the product repository. Existing suites need a native build containing this launcher and policy before they can activate patches.

```json
{
  "channel": "private-preview",
  "suiteAbi": "native-studio-2.0.49",
  "sequence": 2026120301,
  "publicKey": "<operator Ed25519 public key in PEM format>",
  "inbox": "/absolute/path/to/private-studio-patches"
}
```

For public distribution, the explicit channels `stable` and `public-preview` can look for signed patch assets in official `sabbirimon/meshlit` releases. Every other channel requires its configured local inbox for patch delivery. Private source and patch bytes stay within the operator's chosen distribution. Only a release whose signed manifest lists the exact currently selected VSIX as an approved predecessor can stage. Each patch must use a higher sequence, the same suite ABI and the expected Studio publisher and extension ID.

Create the release directory and signed manifest with the command below. It writes locally and does not upload or publish. Set `MESHLIT_STUDIO_SIGNING_KEY` to the path of the signing key. For a network share with large or unreliable writes, stage on the destination filesystem so readers see the finished release directory together.

```sh
node scripts/sign-studio-patch.cjs /path/to/policy.json v2.0.50-studio.1 2026120302 \
  /path/to/new/meshlit-native.vsix /path/to/private-studio-patches \
  /path/to/previous/meshlit-native.vsix
```

The live default-channel check showed the public desktop .5 VSIX announcement while retaining the private build. A separate private-inbox test installed a signed candidate and restored its predecessor with the actual native launcher and VSCodium installer. [Public announcement receipt](evidence/studio-public-announcements.json) · [Private update and rollback receipt](evidence/studio-private-patch-rollback.json)

The default policy in this checkout has no production verification key. The supplied private signing qualification uses an ephemeral test key. To reproduce it on macOS, run `node scripts/qualify-studio-update.cjs RUSTC EDITOR_EXECUTABLE EDITOR_CLI_JS BASE_VSIX PATCH_VSIX NEW_RECEIPT`. The test compiles the Rust launcher, verifies and stages an offline private patch, and checks actual installed VSCodium extension bytes before update, after update and after rollback.
