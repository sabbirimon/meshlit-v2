# Running local sandbox tasks

Use **+ → Create and export → Run a sandbox task** in native Studio, or type `/sandbox` followed by input. Review the data before running the task. The result comes back to chat. In Android experimental builds, open **+ → Tools and workspaces → Task sandbox**. The local page can run a task or cancel it. An agent can call `meshlit_sandbox_task` with a task ID and data.

| Task ID | Input | What it answers |
| --- | --- | --- |
| `text-stats` | Text | How many words, lines, characters and UTF-8 bytes does this input contain? |
| `numeric-stats` | A JSON array such as `[3,5,7]` | What are the count, range, mean, median and 95th percentile? |
| `paired-scores` | An array of rows with string fields `expected`, `baseline` and `candidate` | On the same labelled items, how many predictions improved, regressed or matched the reference? |

For example, paste these rows into **Compare predictions** (`paired-scores`). The baseline and candidate each answer one of the two items correctly. One prediction improves and one regresses, so the overall accuracy is unchanged.

```json
[
  {"expected": "yes", "baseline": "no", "candidate": "yes"},
  {"expected": "blue", "baseline": "blue", "candidate": "green"}
]
```

The three operations execute in a fixed WebAssembly guest with no host imports. The portable guest receives bounded data and has no filesystem, credentials, network or shell. A disposable worker owns execution. The existing Android Linux VM remains a separate operator-controlled environment for workloads that need a guest OS. [Linux runtime](../runtime-and-sandbox.md)

On a physical AQUOS R7, both Android debug flavors ran `[3,5,7]` in the packaged WebView worker with networking, file and content access disabled. Both returned a count of 3 and a median of 5. The same calculation also passed on the x86-64 Android emulator under WebView 113. [R7 APK hashes and device checks](evidence/2026-12-03/android-final-ui-r7.json) · [Emulator results](evidence/2026-12-03/android-final-ui-emulator.json)

## Read a cluster timing trace

Copy the `inter_token_ms` array for one route from the recorded Mac and R7 run into **Numeric statistics**. Repeat for the second route. Using the packaged sandbox on those 15 gaps gave a median of 911 ms for the local baseline and 1,096 ms for the two-worker run. Both routes produced the same 16 tokens. This measurement describes one prompt on that hardware. [Original trace](evidence/2026-12-03/mac-r7-1p5b.json) · [Sandbox results](../desktop/evidence/sandbox-mac-r7-token-gaps.json)

## What the self-rewriting paper contributes

Fan and colleagues let an open 27B model examine its behavior, propose a weight edit and evaluate the edited model with forward passes. Their first protocol raised held-out math accuracy from 57.2% to 58.3%. A later session reached 63.8% on the same 490 problems. Five of the eight sessions in that protocol withdrew their edits. The smaller models in their size comparison failed to produce a useful self-edit. [Revised paper, methods and results](https://arxiv.org/html/2611.21885v3) · [Paper listing](https://huggingface.co/papers/2611.21885)

In Meshlit, run the baseline and candidate on the same held-out items, then compare their labels with `paired-scores`. Preserve the original weights and keep the held-out set separate from tuning. The sandbox computes an exact-label comparison. It does not perform the paper's repeated generations, significance test or weight editing. In our own SmolLM2 test a compressed block ran faster in batches but reduced text quality, which is a reason to keep that candidate experimental. [HyperL measurement](https://github.com/sabbirimon/HyperL-private/blob/main/docs/evidence/packed-swiglu-smollm2.json)
