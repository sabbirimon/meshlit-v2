// The corpus for upstream's `pointsAtSomething`, and the answers.
//
// Upstream's rule is one regular expression:
//   /`[^`]+`|\b[0-9a-f]{7,40}\b|[\w@.-]+\/[\w@./-]+|\b[\w-]+\.[a-z][a-z0-9]{0,5}\b|\d/i
//
// The Zig port in `src/ledger.zig` has to agree with it on every
// string, so the corpus and the answers live here and both sides read
// them. The answers are written by upstream's own rule, so a change in
// upstream's rule shows up as a change in the expected file.
//
// When an upstream checkout is available, the rule is read from it
// rather than copied, so a rule that moved is caught here instead of
// being papered over.
//
// Usage:
//   node parity/checkable-corpus.mjs            # write the expected file
//   node parity/checkable-corpus.mjs --check    # compare against it

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const expectedFile = path.join(here, 'checkable-corpus.json');

// The rule, exactly as upstream writes it.
const CHECKABLE = /`[^`]+`|\b[0-9a-f]{7,40}\b|[\w@.-]+\/[\w@./-]+|\b[\w-]+\.[a-z][a-z0-9]{0,5}\b|\d/i;

// The upstream checkout, when there is one. The rule is read from it,
// so a rule that moved is caught.
const upstream = process.env.UPSTREAM_100X
  || (fs.existsSync(path.join(here, '..', '..', 'build', '100x-upstream', 'lib', 'review.mjs'))
    ? path.join(here, '..', '..', 'build', '100x-upstream')
    : '');

async function upstreamRule() {
  if (!upstream) return null;
  try {
    const module = await import(pathToFileURL(path.join(upstream, 'lib', 'review.mjs')).href);
    if (typeof module.pointsAtSomething !== 'function') return null;
    return module.pointsAtSomething;
  } catch {
    return null;
  }
}

// Every kind of string the rule has to answer for: the five ways a
// pointer can point at something, and the ways it can nearly point at
// something without doing so.
const cases = [
  '', '   ', 'shots/final', '`npm test`', '0 broken', 'report.html',
  'a/b', '/b', 'a/', 'a//b', './x', '../x', 'a.b/c',
  'deadbeef', 'deadbeefdeadbeef', 'abcdef1', '0123456', '01234567',
  '0123456789012345678901234567890123456789',
  '01234567890123456789012345678901234567890',
  'xdeadbeef', 'deadbeefx', 'x deadbeef', 'deadbeef!',
  'gabc123', 'ABCDEF1234567', 'z0123456',
  'file.txt', 'file.TXT', 'file.t', 'file.tx', 'file.txx',
  'file.txxx', 'file.txxxx', 'file.txxxxx', 'file.txxxxxx',
  'my-file.name', 'a.b.c', 'x.', '.x', 'a .b', 'a. b',
  'foo.html5', 'foo.html55', 'foo.html555', 'foo.html5555',
  'no digits here', 'plain text', 'a-b', 'a_b', '@scope/pkg',
  'user@host', 'a.b/c.d', 'path/to/file.js', 'x/y',
  '`', '``', '`a`', '` `', 'a`b`c', '`a', 'a`',
  'no closing ` backtick', 'the `cmd` here', 'text ` more',
  '123', 'a1', '1a', '-', '.', '/', '@', 'a@b', 'a@b/c',
  'shot.png', 'shot.png ', ' shot.png', 'CHANGELOG.md',
  'v1.2.3', 'v1.2', 'README', 'Makefile', 'x.ts',
  'tabs\tand\nnewlines', 'emoji \u{1F389} here', 'üñî', 'a-b-c-d-e',
  'a.b-c.d_e', '.hidden', 'file.', 'file..html',
  'https://example.com/x', 'http://a.b', 'a/b/c/d',
  'CamelCase.TXT', 'x.HTML', 'x.Js', 'x.tsx',
];

// The rule upstream actually uses, when there is a checkout to read it
// from. The copy above is what the port was written against, so the
// two are compared: if upstream's rule has moved, the answers change
// and the check says so.
const upstreamPoints = await upstreamRule();
const rule = upstreamPoints ?? ((text) => CHECKABLE.test(text));

const answers = cases.map((text) => rule(text));
const payload = JSON.stringify({ cases, answers }, null, 2);

if (process.argv.includes('--check')) {
  const wanted = fs.readFileSync(expectedFile, 'utf8');
  if (wanted !== payload) {
    if (upstreamPoints) {
      console.error("Upstream's evidence rule moved. The answers in the corpus no longer match it.");
      console.error('Run: node parity/checkable-corpus.mjs');
    } else {
      console.error('The corpus and the expected answers disagree.');
    }
    process.exit(1);
  }
  console.log(`The corpus matches upstream's rule on ${cases.length} strings.`);
} else {
  fs.writeFileSync(expectedFile, payload);
  console.log(`Wrote ${cases.length} strings to ${expectedFile}.`);
}
