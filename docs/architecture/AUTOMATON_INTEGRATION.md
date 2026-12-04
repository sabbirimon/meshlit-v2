# Automaton in Meshlit

**Design proposal · 4 December 2026.** The target is source-level integration with three selectable modes and one chat entry point. The baseline for this plan is private Meshlit `b749f95` and Conway Automaton `0.2.1` at `d8f816881fd24b6f5e3d616e59edec387a447667`. The design below records the target. The implementation status and supported combinations are recorded in the [Automaton user guide](../../companions/automaton/README.md). [Reviewed upstream tree](https://github.com/Conway-Research/automaton/tree/d8f816881fd24b6f5e3d616e59edec387a447667)

## What a user can choose

| Mode | Code that does the work | What a switch means |
| --- | --- | --- |
| Original Conway | A separately packaged build of the complete pinned source, including its runtime, creator CLI, native dependencies, constitution and MIT notice. Conway owns its configuration, identity, state, schedules and lifecycle on the selected host. | Select an existing instance or set up an original profile on a supported host. Show its version, connection and actual capabilities. Native creator operations remain available even where Studio initially lacks an equivalent control. |
| Meshlit | Meshlit's own run controller uses Meshlit model routes, trusted devices, project memory and approved tools. Adopt tested Conway code for selected functions, starting with repeated-call detection. | Start a task on this device with a Meshlit profile. A local-only task must work on a clean machine without a Conway account, wallet, cloud key or live internet connection once the model is installed. |
| Hybrid | One Meshlit run combines explicitly selected Conway and Meshlit implementations for individual steps. A step records its implementation, model and execution owner. | Choose a recipe or override the implementation for a supported step. The first recipe uses Conway's plan validation and task dependencies, Meshlit inference and Meshlit's local task sandbox. Later recipes can accept a result from a paired Conway host. |

Mode selection applies to the next run in that chat. To continue an active task in a different mode, pause after a completed step and preview the goal, selected artifacts and remaining work to transfer. Create a linked successor run. The original run keeps its history. Switching the view or closing Studio must not imply that a separately running Conway instance has stopped.

## Source adoption by feature

Classify each exported feature and creator command in a machine-readable inventory during the first milestone. For each entry record source path, pinned revision, license, owner, original entry point, custom or hybrid equivalent, platform dependencies, upstream test and Meshlit acceptance evidence. Track upstream support, Studio UI coverage and verified execution separately.

| Feature and upstream implementation | Meshlit implementation and hybrid opportunity |
| --- | --- |
| Agent turns, context, policy and repetition checks in `src/agent` | Keep the original turn loop in the Conway host package. Reuse the small `LoopDetector` module and its idle-tool classification in the desktop hybrid worker. Adapt Meshlit tool events into stable names and arguments, with tests for legitimate retries. Meshlit owns cancellation and enforces its permissions at dispatch. |
| Planning and task dependencies in `src/orchestration/planner.ts`, `plan-mode.ts` and `task-graph.ts` | Run the real plan validator and graph operations inside the pinned Node worker. They have dependencies on upstream types, SQLite and model clients. Give hybrid runs their own store. Pass typed plan and completion events to Studio. Add a Meshlit planner as an independently selectable implementation of the same task contract. |
| Memory, identity narrative and skills in `src/memory`, `src/soul` and `src/skills` | Keep original memory and SOUL history in the original profile. Reuse the upstream skill format parser for import previews, recording provenance and required capabilities. Map user-selected notes and results into Meshlit project memory. A parsed skill becomes available for execution through the ordinary grants for that profile. |
| Models, budgets, credits and survival in `src/inference`, `src/conway` and `src/survival` | Preserve Conway's model routing, real credit balance and survival tiers in Original. Meshlit plans against available memory, battery, model availability and optional provider budgets. Hybrid records the actual provider and units per step. Missing provider prices or usage stay unknown. |
| Heartbeats, state and observability in `src/heartbeat`, `src/state` and `src/observability` | Original owns its heartbeat database. Meshlit schedules bounded, named work on one designated host and journals completed steps. Hybrid uses one scheduler per job. Publish lifecycle events to chat so reopening a window reattaches to the same job. |
| Wallet, creator CLI, signed inbox, registry and funding in `src/identity`, `src/social`, `src/registry` and `packages/cli` | Preserve upstream tools and their native setup. Surface public identity, registration, balances and delivery state where available. Wallet material stays with the original host. A Meshlit device ID and an upstream wallet identity can be associated by the owner and revoked independently. |
| Self-modification, replication, lineage, constitution and cloud services in the original tree | Retain the original source and test inventory. Studio can inspect lineage, proposed revisions and audit history. Meshlit custom improvements use versioned candidate skills, evaluation and rollback. Meshlit child jobs have an owner, a bounded task and their own receipt. Keep source updates and decisions about new infrastructure under operator control. |

Upstream exports its main entry point, config and database entry points. Most planning and memory modules are internal. Put a small, revision-specific adapter beside the pinned source and compile it against that revision. Keep application imports on the Meshlit side of this adapter. Desktop and Android can then share behavior through a versioned message contract. Android can use a paired host for the full Node runtime while its native Kotlin controller continues serving local tasks. [Upstream package definition](https://github.com/Conway-Research/automaton/blob/d8f816881fd24b6f5e3d616e59edec387a447667/package.json)

## Chat and settings

- Add **+ → Automaton** and **/automaton** in General Chat. Preserve the draft while selecting a mode. The run card shows the objective, current step, implementation, model or device, elapsed time, actual usage when supplied, and Pause, Stop or Reconnect according to host support.
- Add a searchable **Settings → Automaton** destination. **Modes & profiles** manages the default and per-chat overrides. **Runtimes & routes** shows the installed build, compatible capabilities, eligible providers and paired workers. **Tools & data** shows existing grants, selected inputs, destination and memory retention. **Runs** shows jobs, results, interruptions and recoverable checkpoints.
- Expose useful reasons for unavailable choices. Examples include a missing model, an unpaired host, unsupported graph operation, expired provider credential or an out-of-date worker protocol. Open the existing model, pairing or credential screen directly from the affected choice.
- Desktop entry points are the native Studio extension's `welcome.cjs`, `studio.cjs` and `operations.cjs`. Extract the model invocation portion of `generate` behind a cancellable call that returns data. Keep chat history and rendering at the caller so internal planning steps do not appear as user messages. Android should attach at `ChatController` and the existing settings navigation after the desktop contract has fixtures.

## Compute and tool selection

Each step declares an operation, required capabilities, input references, eligible destinations, maximum duration and resource budget. The router filters using protocol compatibility, live capability evidence, sharing grants and model fit before applying the selected preference. Offer **Local only**, **Prefer local**, **Choose a route** and **Automatic within my allowed routes**. Show which data would leave the device. A failure can move work only to a destination covered by the run's policy.

| Destination | Execution path | Acceptance evidence |
| --- | --- | --- |
| This device | Existing Studio model or Android on-device inference, with local tools where available | Offline run with a real model, local result and working Stop |
| Cloud provider | Existing configured model adapter and endpoint-bound credential | Human-enabled provider receives the selected task input, returned model identity and available usage are recorded |
| Paired local or remote host | Existing paired chat or authenticated host adapter with a capability handshake | Verified host identity, task receipt, revocation and disconnect behavior on each supported transport |
| Local cluster | Whole jobs on capable members, or the existing pipeline for qualified model-layer execution | Job receipt for dispatch, or distinct placement and execution evidence from participating workers for a split model |
| Remote or mixed cluster | Approved direct or relay routes and a qualified cluster coordinator | Endpoint identity, compatible workers, measured transfer and interruption behavior for the exact topology |

A peer advertising model chat does not establish support for a multi-worker pipeline. Record both the run coordinator and actual execution location. A new provider, tool or worker advertises a named operation, input/output schema and protocol version. It becomes selectable after passing the same contract checks as built-in adapters. [Meshlit compute routes](COMPUTE_ROUTES.md) · [Execution ownership and recovery](COMPUTE_OWNERSHIP.md)

## Run contract, recovery and upgrades

- **Contract v1.** Start with capability discovery, submit, inspect, read events from a cursor, request stop and retrieve result. Negotiate pause and checkpoint recovery independently. Use a stable run ID, step ID, attempt ID, idempotency key and increasing event sequence. Persist a snapshot of the chosen mode, adapter versions, route policy and input digests with each run.
- **Single owner.** Meshlit owns the chat-visible job. Exactly one adapter owns each execution attempt. On a lost acknowledgment, look up that attempt before any retry. If a provider cannot establish the outcome, surface uncertainty and retain the receipt for reconciliation. Only replay an operation automatically when its adapter proves replay is safe.
- **Stop and resume.** Persist stop intent before contacting the host. Display “Stop requested” until the executing host acknowledges it. A step delivers one terminal result. Reconnect by cursor, ignore duplicate events, and restore only checkpoints compatible with the runtime, model and input digests.
- **Persistence.** Keep config, references to credentials, and run receipts separate. Translate upstream status into typed fields. Upstream status opens its normal database and its database constructor applies migrations. Implement passive inspection via a compatible, read-only adapter or a host-produced snapshot. Do not scrape creator CLI logs into chat.
- **Evolution.** Pin the upstream revision, build inputs, native-module ABI and notices. Add source-level contract fixtures and a feature diff for each upgrade. Stage a candidate against an isolated copy of state, run migration and restore tests, then switch compatible new runs. Keep the previous binary and a compatible backup together. Older clients should skip optional fields and decline unsupported required capabilities.

## Delivery order and acceptance

| Stage | Deliverable | Exit test |
| --- | --- | --- |
| 1. Upstream baseline | Reproducible source package, feature/command inventory, platform matrix, license and dependency receipts | Build the exact revision on the first desktop host, run upstream tests, record skipped or service-dependent cases, and open a disposable original profile. |
| 2. Two independent runtimes | Original host adapter, offline Meshlit run controller, chat selector and dedicated settings | Complete one original task and one local Meshlit task from the same chat. Verify profile isolation, independent failure states, persistence after restart and ordinary chat regression. |
| 3. First hybrid recipe | Conway plan validation and task-graph code, Meshlit model route and local numeric sandbox, one run timeline | From chat ask for the count and mean of 2, 4 and 6. Verify dependency order, the upstream component revision, a real sandbox receipt for count 3 and mean 4, and a final answer linked to that receipt. Stop after planning, restart and resume exactly once. |
| 4. More execution routes | Cloud, paired LAN host, remote host and cluster adapters as each qualifies | Replay the same task per route. Exercise lost reply, permission revocation, unsupported model and worker loss. Distinguish a completed distributed job from a completed layer-split inference. |
| 5. Android and upgrades | Chat and settings parity, paired Original host, local Meshlit execution, version negotiation and rollback | Run on a physical phone, reconnect after backgrounding, compare its receipt with desktop, upgrade an older profile, restore a backup and prove an older client can still inspect a supported run. |

The first useful release is stage 3. It demonstrates two real codebases participating in one result and gives future adapters a small contract to implement. Promote individual platforms and routes as their evidence arrives. Publish the compatibility matrix with each build so the word “Hybrid” always maps to identifiable code and an observable result.
