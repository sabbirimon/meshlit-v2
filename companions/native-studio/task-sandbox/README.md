# Built-in task sandbox

The desktop and browser adapters expose the same fixed tasks. Each accepted job creates a disposable worker and instantiates a bundled, freestanding WebAssembly guest. The guest has zero imports. Its only exports are its own memory, two pointers and three fixed computation entry points. It receives a bounded byte buffer and returns numeric fields. The guest has no clock, random source, file, network, process, WASI or shell capability. The signed application and its JavaScript worker wrapper remain trusted code.

Use the desktop entry point with an AbortSignal. Browser pages load `task-sandbox-core.js` and `task-sandbox-browser.js` as classic scripts and use `MeshlitTaskSandbox.runTask` with the same arguments.

```js
const {runTask} = require('./task-sandbox.cjs');
const result = await runTask('paired-scores', [
    {expected: 'ready', baseline: 'retry', candidate: 'ready'},
    {expected: 'retry', baseline: 'retry', candidate: 'retry'},
], {signal: controller.signal});
```

| Task | Input | Result and interpretation |
| --- | --- | --- |
| `text-stats` | A string | UTF-8 byte count, Unicode scalar count, whitespace-delimited words and logical lines. CRLF counts as one line break. CR, LF, line separator and paragraph separator are also recognized. Empty text has zero lines. A trailing break creates a final empty line. Scalar counts can exceed visual grapheme counts. |
| `paired-scores` | Matched objects containing string fields `expected`, `baseline` and `candidate` | Counts correct labels in both runs, improvements and regressions. Accuracy is correct/count and the delta is candidate minus baseline. Comparison uses exact UTF-8 after validating Unicode. Supply the same held-out items to both models and keep them out of tuning. |
| `numeric-stats` | A nonempty array of finite numeric samples | Count, minimum, compensated arithmetic mean, median, nearest-rank p95 and maximum. Use one unit throughout a sample, e.g. request latency in milliseconds. |

The wire input limit is 256 KiB, with a maximum of 8,192 items and 2,048 UTF-8 bytes per label. The guest memory is fixed at 320 KiB. Worker runtimes allocate their own process memory. Each interface allows two concurrent jobs. Deadline defaults to 10 seconds, capped at 30 seconds, and includes worker startup. Abort or deadline expiry terminates the worker. These operations perform local measurements and summaries. Training and inference continue to use the configured compute runtime.

## Rebuild and verify

The 2,322-byte guest was compiled with the Studio toolchain's Zig 0.17.1. The generator also embeds the SHA-256 for auditing. No compiler is needed at runtime.

```sh
python3 scripts/build-studio-task-wasm.py --zig dist/Meshlit-Studio/toolchain/zig --check
node --test companions/native-studio/extension/task-sandbox.test.cjs
MESHLIT_TEST_CHROMIUM=/path/to/chromium node scripts/qualify-studio-task-sandbox.cjs /new/path/receipt.json dist/Meshlit-Studio/meshlit-native.vsix
```

The browser qualification uses the Playwright installation under `tests/e2e`. Package copies of `task-sandbox-{core,payload,worker,browser}.cjs` under their corresponding `.js` names for Android. Serve the scripts from the same local application origin as the page with JavaScript MIME types. Content Security Policy can restrict script/worker sources to self, allow WebAssembly compilation via `'wasm-unsafe-eval'`, and prohibit connections via `connect-src 'none'`. Browser jobs read the precompiled guest from the trusted bundled payload. The five native Studio `.cjs` files are included by the existing VSIX packager.
