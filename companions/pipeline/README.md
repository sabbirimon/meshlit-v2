# Native host worker without the Android app

A Linux server/NAS or desktop can join the phone's approved layer-worker list
without installing Meshlit. `worker.py` starts an installed CPU GGML RPC worker
on loopback and serves the same certificate-pinned/token-authenticated TLS
protocol as Android, including live capability offers. Python standard library
only; `psutil` is optional for additional platform memory probes.

Build the pinned native worker on the target host using
`python3 scripts/build-pipeline-native.py`; it is architecture/OS specific.
The default build is CPU-only. GPU/NPU acceleration needs a separately verified
compiled backend and is not claimed by this script. The RPC interpreter remains
experimental: enroll trusted operator-owned hosts only.

Create a private working directory and a TLS certificate (for example with
OpenSSL), record its SHA-256 fingerprint independently, and create a random
32–128 character token in a mode-0600 file. Keep private keys/tokens outside Git.

```sh
python3 companions/pipeline/worker.py \
  --native build/pipeline-host/bin/ggml-rpc-server \
  --certificate /absolute/private/worker.crt \
  --key /absolute/private/worker.key \
  --token-file /absolute/private/pairing-token \
  --node-id 45c9f304-58ae-4248-b8f8-7a419a36cc97 \
  --bind 192.168.1.20 --port 50551 --threads 2
```

Select an actual private interface address. Default bind is loopback. Add the
host/fingerprint/token in Meshlit Network → Add approved worker. Both Android
and host must use the pinned runtime revision. Use an operator-verified
`--memory-budget-mb` limit when memory probing is unavailable, or to lower the
advertised budget. A budget estimate is not a hardware memory reservation.

This is a compute companion. It does not yet implement web enrollment, SSH
installation, phone-replicated task state, NAS checkpoint storage or failover.
No downloaded shell commands or automatic SSH elevation are used.

### Optional Goose layer planner

Build `layer-placement.goose` with Goose revision `2239b92eb2ae0e8f390f98640b09ff57a17698fc`, using `goose build companions/pipeline/layer-placement.goose -o layer-placement`. The arguments are block count, combined weight/KV bytes, per-worker overhead bytes and each worker's admitted capacity in bytes. It prints one integer count per worker in input order. The algorithm preserves a spare layer per worker and uses exact integer comparisons to break utilization ties in roster order. Android uses its in-process Kotlin implementation.

Pass the executable to `scripts/prove-layer-rpc.py --goose-planner PATH --blocks N --kv-bytes K --worker-budget-bytes A B` along with the normal model, runtime and output paths. The harness validates the counts against the provided budgets and passes them to the actual two-worker model server. These capacities are operator estimates. Native placement and completion are checked independently.

On an Intel Mac, the Goose and Kotlin allocators agreed on 52 deterministic inputs covering ties, heterogeneous capacities, 64 workers and 28 rejected cases. The Goose planner placed Qwen2.5 0.5B weights with a 14/10 split across two CPU RPC processes and matched all 32 output tokens from the single-process baseline. Both workers ran on the same host.

The host build writes a worker manifest alongside the executable. Move the two together when installing. The launcher checks the reviewed source revision, host ABI and SHA-256, then runs a private snapshot. Each new pairing records the digest supplied by the host. After a host binary upgrade, review its new build receipt and pair it again. An existing host pairing needs a fresh approval before placement if its stored record lacks the digest. Workers send the age of their memory reading with the capability offer.

### Measure host streaming placement

Use the existing native binaries and a Python environment with `psutil` installed.
From the repository root, run the same model locally and across two loopback CPU workers.

```sh
python3 scripts/verify-pipeline-host.py \
  --model app/src/main/assets/models/qwen2.5-0.5b-instruct-q4_k_m.gguf \
  --sha256 74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db \
  --reference-kernels --tokens 64 --profile-runs 5 \
  --output build/streaming-comparison
```

Read `proof.json` for measured startup through the first token, warm request-to-first-token
times and throughput across sequential warm requests. The harness checks every token ID
against the non-streaming response and checks that both workers received model buffers.
It samples the sum of process RSS every 50 ms during generation. Shared pages can count
more than once. The model is hashed before startup, so the OS file cache can be warm.
Repeat across physical devices before using these timings for placement decisions.

### Recover a Meshlit job on a HyperL fleet

With the matching HyperL Python SDK installed, use `hyperl_job.py` from this
directory for a job assigned to an approved fleet origin and tenant certificate.
Supply a stable Meshlit job ID, a private SQLite path and your approved client
certificate, key and CA. A submit reads a JSON file with `pool`, `profile` and
`payload`. The two commands that follow need only the saved ID and provider settings.

```sh
python3 hyperl_job.py submit --job experiment-17 --work work.json --database jobs.sqlite \
  --provider "$PROVIDER" --certificate "$CERT" --key "$KEY" --ca "$CA"
python3 hyperl_job.py status --job experiment-17 --database jobs.sqlite \
  --provider "$PROVIDER" --certificate "$CERT" --key "$KEY" --ca "$CA"
python3 hyperl_job.py stop --job experiment-17 --database jobs.sqlite \
  --provider "$PROVIDER" --certificate "$CERT" --key "$KEY" --ca "$CA"
```

The client saves the request digest before submission and reads provider status by
the same tenant-scoped key after a disconnect. It persists Stop intent and the accepted
terminal receipt. A provider lease expiry leaves the outcome uncertain. Reopen the same
database with the same provider identity to reconcile a missing acknowledgment.

### Measure CPU placement with a USB phone

With one authorized ARM64 Android device, the native host binaries and a matching
ARM64 worker build, run the following from the repository root. The harness stages
the worker under a unique temporary device directory and checks its digest.
It interrupts only that worker after the first token of a separate request.

```sh
python3 scripts/qualify-usb-placement.py \
  --model app/src/main/assets/models/qwen2.5-0.5b-instruct-q4_k_m.gguf \
  --sha256 74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db \
  --worker build/pipeline-android-arm64-v8a/bin/ggml-rpc-server \
  --output build/usb-placement-new
```

A nonzero exit on a numerical mismatch preserves both sequences in `phone.json`.
The capture includes the phone's before/after thermal and memory samples. Host RSS
covers local processes only. This fixture uses a temporary loopback worker over USB.
App-managed pair approval and revocation have a separate instrumentation test.

For the app-managed TLS path, install the private V1 native test APK and its
instrumentation runner. Run `python3 scripts/qualify-paired-host.py` to stage two
separately authenticated, 1,536 MiB-capped worker processes on the same host.
Use `--test-package com.meshlit.privateqa.test` when the test APK is built with
`-Pmeshlit.v1TestApplicationId=com.meshlit.privateqa.test`. The two-worker mode
keeps the phone as coordinator. With `--workers 1`, it also has to admit local
model layers. The test requires a completed generation, then revokes one peer
during a second generation, checks that the interrupted request cannot succeed,
and restores the previous group and coordinator policy.

With both phones attached, pass `--first-phone <R7 serial> --serial <Samsung serial>`
to `qualify-usb-placement.py`. The Mac coordinates and runs the local reference.
The forwarded worker endpoints correspond to the two selected phones. For app-managed
TLS use `qualify-paired-host.py --serial <coordinator serial> --host-address <private Mac IPv4>`
to carry model traffic on the private LAN.
