# Approved compute routes and CPU reproducibility

## Compute relay

On the relay device, pair the intended terminal worker in **Sharding and workers**, then select **Host a worker → Relay to** that peer. Share the new session QR with the coordinator. Each relay authenticates its inbound coordinator and independently verifies its approved downstream certificate and token. It can read the compute traffic. A coordinator cannot supply an onward address. Each capabilities request refreshes the terminal worker’s measurements. Removing approval or stopping the relay closes its connections. Starting a new relay requires a fresh pairing token.

The advertised path lists up to three relay IDs, nearest first. Admission excludes repeated nodes and any path returning to its coordinator. Operators select the route. Discovery does not elect relays, route arbitrary traffic, or provide transparent failover. The installed Android virtual-device test exercised one relay and a real Mac CPU terminal, including failed authentication, device count and revocation. Longer paths have bounded-path unit coverage. [Android test record](evidence/2026-12-02/virtual-device.json)

## Reference CPU profile

On macOS or Android with the reviewed native source available, build the additional binaries using `python3 scripts/build-pipeline-native.py --reference-cpu`. For Android, add `--android --abi arm64-v8a --ndk PATH` or select `x86_64`, then assemble the app. Add `--trace` to build the numerical diagnostic. The build script verifies the source revision first. Host reference binaries and their manifest live in the build directory with suffix `-ref`. Optional Android binaries use separate library names. With these installed, select **Reference CPU arithmetic** on each participating Android device before starting. The coordinator admits workers with the same profile. Existing unlabelled offers use the optimized profile.

The diagnostic runs eleven fixed token IDs and records the last contiguous FP32 row at each graph operation. Run `meshlit-cpu-trace MODEL >device.rows` on each target with the identical model digest, then `python3 scripts/cpu-parity/compare.py first.rows second.rows`. Both profiles sampled 726 rows on the Intel Mac and AQUOS R7. The first optimized divergence was the first query projection, with a maximum error of 2.38e-7 in that row. The final logit maximum error was 0.42036. The reference profile produced identical final logits for this prefix. An intermediate activation still differed by 7.45e-9. [Optimized trace](evidence/2026-12-02/optimized-cpu-trace.json) · [Reference trace](evidence/2026-12-02/reference-cpu-trace.json)

## Three-node result

The Mac coordinated the physical ARM64 AQUOS R7 and a virtual x86-64 Android worker over ADB. Both held model layers. The reference profile reproduced all 16 local greedy tokens on the split route for the pinned Qwen2.5-0.5B Q4_K_M artifact. Removing the virtual worker after the first streamed token prevented completion. The reference run measured 0.81 warm tokens/s locally and 0.33 split. The comparison build measured 6.46 and 1.96 respectively and diverged at token eight. The runs shared a development host with the emulator. These results support explicit reproducibility testing for this model and prompt. Other models, prompts, devices and sustained performance need independent qualification. [Reference cluster receipt](evidence/2026-12-02/reference-three-node.json) · [Comparison receipt](evidence/2026-12-02/optimized-three-node.json)

## December 3 route qualification

A coordinator now probes the approved group to discover available routes to each terminal. It prefers fewer hops and verifies that alternative paths agree on identity, binary, ABI and CPU profile. A relay operator can let Meshlit select a reachable approved downstream destination. SDK clients can discover direct and forwarded recipe routes through supplied approved endpoints. Pairing remains a deliberate action at each hop.

The tested mixed x86‑64 and ARM64 reference profile admits automatic placement for two pinned model hashes. Other automatic CPU placements use a compatible local ABI family. A 1,117,320,736-byte Qwen2.5-1.5B model placed 15 layer indices on the physical Mac worker and 14 on the physical AQUOS R7. The Mac also coordinated. The split and local reference runs matched all 16 greedy tokens. Interrupting the R7 after the first token prevented a completed response. The local baseline fit in memory, and transport used USB forwarding. The measurements establish reference parity for the fixtures exercised. [Physical measurements](evidence/2026-12-03/mac-r7-1p5b.json)

The Android SDK has its own durable recipe protocol. It commits a terminal claim and result separately, binds the ticket to the terminal and runtime digest, and permits authenticated lookup through approved relays. Model layer offload and the SDK recipe journal have separate lifecycles. [SDK usage](../../meshlit-sdk/README.md)
