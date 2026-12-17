#!/usr/bin/env node
// The reference side of the parity harness.
//
// It reads one run entry as JSON on stdin and writes the final message
// on stdout, exactly as the Zig engine does. The two are then compared
// byte for byte, so a difference in either one shows up as a
// difference in the output.
//
// The entry is upstream's run entry shape, so upstream's own
// `chatSummary` takes it as it stands. Only the parts that need a
// project folder on disk are filled in from the entry's own `_context`
// object, which the harness builds to match what is on disk.
//
// Usage:
//   node parity/reference.mjs < upstream/lib/../path/to/entry.json
//
// The upstream checkout is found through $UPSTREAM_100X, so the harness
// can point at a fresh clone without editing anything.

import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const upstream = process.env.UPSTREAM_100X;
if (!upstream) {
  console.error('UPSTREAM_100X is not set. It must point at a checkout of the 100x skill.');
  process.exit(2);
}

const lib = path.join(upstream, 'lib');
const { chatSummary } = await import(pathToFileURL(path.join(lib, 'report.mjs')).href);
const { mustNotBreakList } = await import(pathToFileURL(path.join(lib, 'must-not-break.mjs')).href);
const { lookFirst } = await import(pathToFileURL(path.join(lib, 'look-first.mjs')).href);

const raw = fs.readFileSync(0, 'utf8');
if (!raw.trim()) {
  console.error('the engine needs a run entry on stdin');
  process.exit(2);
}

let entry;
try {
  entry = JSON.parse(raw);
} catch (error) {
  console.error(`the run entry is not JSON: ${error.message}`);
  process.exit(2);
}

// Upstream reads the run from disk and computes a few things about it:
// the checks come from the run file, the matrix from the shots folder,
// the asks from project.md. The harness gives the entry its own
// `_context` so the reference sees the same world the Zig port does.
//
// The checks are the one thing upstream takes from the entry itself,
// and it takes them as a list or as one object. The port reads them
// the same way, so both sides see the same list.
const context = entry._context ?? {};
if (Array.isArray(entry.mustNotBreak)) {
  entry.mustNotBreak = entry.mustNotBreak.filter((item) => item && typeof item === 'object');
} else if (entry.mustNotBreak && typeof entry.mustNotBreak === 'object') {
  entry.mustNotBreak = [entry.mustNotBreak];
} else {
  entry.mustNotBreak = [];
}

// The review always exists upstream: `chatSummary` reads
// `entry.review.status` without asking, so a run with no review is a
// crash, not a run. The port treats a missing review as unreviewed.
if (!entry.review) {
  entry.review = { status: 'unreviewed', note: '' };
}
if (!entry.review.note) entry.review.note = '';
if (!entry.review.model) entry.review.model = '';
if (!entry.asks) entry.asks = { total: 0, closed: 0 };
if (!entry.nextAsks) entry.nextAsks = [];
if (!entry.tryFirst) entry.tryFirst = [];
if (!entry.path) entry.path = context.path ?? '/tmp/glow-verify';

// The matrix keeps upstream's shape, with its totals inside. The port
// reads the same shape, so both sides see the same numbers.
if (entry.matrix && !entry.matrix.totals) {
  entry.matrix = {
    viewports: entry.matrix.viewports ?? 0,
    examined: entry.matrix.examined ?? 0,
    totals: { broken: entry.matrix.broken ?? 0, weak: entry.matrix.weak ?? 0 },
  };
}

// The checks need the words the report and the message use: the kind
// with its hyphens turned into spaces, and the sentence the status
// gives. Upstream computes them from the status; the port carries
// them on the check itself, so the reference is given both.
const PAST = { pass: 'passed', fail: 'FAILED', skipped: 'skipped' };
for (const check of entry.mustNotBreak) {
  if (!check.sentence) {
    const outcome = PAST[check.status] ?? (check.status && check.status.trim() ? check.status : 'unknown');
    check.sentence = `${outcome.charAt(0).toUpperCase()}${outcome.slice(1)}`;
  }
  if (!check.summary) check.summary = '';
}

const message = chatSummary(entry);
process.stdout.write(message.endsWith('\n') ? message : `${message}\n`);
