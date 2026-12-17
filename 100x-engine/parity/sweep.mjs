#!/usr/bin/env node
// The sweep: every mix of optional data a run can have.
//
// The fixtures in `fixtures/` are hand-written and cover the rules the
// verifier knows. They do not cover the shapes: a run with a judge
// that said no, a run with a broken matrix, a run with four next asks,
// a run whose text carries a line break or a control code.
//
// This writes one entry per mix into the folder it is given, so the
// parity harness compares the two implementations over all of them.
//
// The list of fields is the one the upstream property checker
// explores, so a shape the property checker knows is a shape both
// implementations are compared on.
//
// Usage:
//   node parity/sweep.mjs <folder>

import fs from 'node:fs';
import path from 'node:path';

const folder = process.argv[2];
if (!folder) {
  console.error('usage: node parity/sweep.mjs <folder>');
  process.exit(2);
}

const TITLE = 'Glow';
const WHY = 'The first tap lights the screen. Nothing else is claimed.';
const MOMENT = 'The first tap lights the whole screen.';
const SAY = { ship: 'ready to ship', fine: 'fine', dud: 'needs work' };
const STEPS = ['Tap once and watch the glow', 'Tap five times fast', 'Turn the phone sideways', 'Hold it and let go'];
const CHECKS = [
  { kind: 'numbers', status: 'pass', summary: '40 cases match a hand count, 0 failing' },
  { kind: 'screen-sizes', status: 'fail', summary: '3 broken of 212 elements' },
];
const REASONS = [
  { title: 'Upgrade button clipped at 320px', state: 'fixed' },
  { title: 'A second tab erases newer notes', state: 'left' },
  { title: 'The total ignores a refund', state: 'disagreed' },
  { title: 'Dark mode hides the border', state: 'left' },
  { title: 'The empty list has no hint', state: 'left' },
];
const NEXT = ['Save a list of friends', 'Round up to the dollar', 'Share the split as a picture', 'Add a tip jar', 'Dark mode'];
const LAST_READY = { ready: true, notready: false, silent: null };

// A value with a line break in the middle of it, the way a judge or a
// hurried owner types one, or with control codes in it, the way a
// copied page can carry them.
const CONTROL = ' \u001b\u0007\u0000\u009b ';
const broken = (style, text) => (style === 'multi' ? text.replace(' ', ' \n\n ') : style === 'control' ? text.replace(' ', CONTROL) : text);

const VALUES = {
  verdict: ['ship', 'fine', 'dud'],
  judge: ['other', 'same', 'solo'],
  review: ['reviewed', 'unreviewed'],
  rounds: ['none', 'ready', 'notready', 'silent'],
  reasons: [0, 1, 3, 4],
  checks: [0, 1, 2],
  matrix: ['none', 'ok', 'broken', 'skipped'],
  asks: [0, 1],
  work: [0, 1],
  nextAsks: [0, 2, 3, 4],
  text: ['plain', 'multi', 'control'],
  blank: [0, 1],
  steps: [1, 3, 4],
  url: [0, 1],
};

const START = { verdict: 'ship', judge: 'other', text: 'plain', blank: 0, review: 'reviewed', rounds: 'ready', reasons: 0, checks: 1, matrix: 'ok', asks: 1, work: 0, nextAsks: 2, steps: 3, url: 1 };
const ISOLATED = ['verdict', 'judge', 'text', 'blank'];

// The entry the message is built from.
function entryOf(s) {
  const reviewed = s.review === 'reviewed';
  const b = (text) => broken(s.text, text);
  return {
    title: b(TITLE),
    pitch: 'PITCH-SENTENCE-THAT-THE-CHAT-MESSAGE-NO-LONGER-CARRIES.',
    verdict: s.verdict,
    verdictWhy: b(WHY),
    moment: b(MOMENT),
    runCmd: b('npm start'),
    url: s.url ? 'http://localhost:5173' : undefined,
    tryFirst: STEPS.slice(0, s.steps).flatMap((step, index) => (index === 0 && s.blank ? [step, '   '] : [step])).map(b),
    mustNotBreak: CHECKS.slice(0, s.checks).map((check) => ({ ...check, summary: b(check.summary) })),
    review: reviewed
      ? {
          status: 'reviewed',
          model: 'model-x',
          sameAsBuilder: s.judge !== 'other',
          solo: s.judge === 'solo',
          flags: 3,
          fixed: 2,
          rounds: s.rounds === 'none' ? undefined : { held: 2, planned: 3, lenses: ['the code and how it behaves'], lastReady: LAST_READY[s.rounds], why: s.rounds === 'notready' && s.reasons ? REASONS.slice(0, s.reasons).map((reason) => ({ ...reason, title: b(reason.title) })) : undefined },
        }
      : { status: 'unreviewed', note: 'no judge was available' },
    matrix: s.matrix === 'ok' ? { totals: { broken: 0, weak: 1 }, viewports: 15, examined: 148 } : s.matrix === 'broken' ? { totals: { broken: 4, weak: 1 }, viewports: 15, examined: 148 } : undefined,
    matrixSkipped: s.matrix === 'skipped' ? 'a command line tool has no screen' : undefined,
    asks: { closed: s.asks ? 2 : 0, total: s.asks ? 3 : 0 },
    work: s.work ? { minutes: 120, totalMinutes: 180, rounds: 4 } : undefined,
    nextAsks: NEXT.slice(0, s.nextAsks).map(b),
    path: '/tmp/glow-verify',
  };
}

// Every combination of the fields, with the isolated ones tried on
// their own so the sweep stays a few thousand entries rather than
// millions.
function* combos() {
  const fields = Object.keys(VALUES);
  // Each field takes its first value unless it is one of the four
  // that are tried on their own.
  const base = { ...START };
  yield { ...base };

  for (const field of fields) {
    for (const value of VALUES[field]) {
      if (value === base[field]) continue;
      const next = { ...base };
      next[field] = value;
      yield next;
    }
  }

  // The pairs that matter: the judge with the rounds, the rounds with
  // the reasons, the checks with the matrix, the text with everything
  // else that carries text.
  const pairs = [
    ['judge', 'rounds'], ['judge', 'review'], ['rounds', 'reasons'],
    ['rounds', 'review'], ['checks', 'matrix'], ['checks', 'review'],
    ['matrix', 'review'], ['text', 'review'], ['text', 'checks'],
    ['text', 'rounds'], ['text', 'nextAsks'], ['blank', 'steps'],
    ['asks', 'review'], ['work', 'review'], ['url', 'review'],
  ];
  for (const [left, right] of pairs) {
    for (const leftValue of VALUES[left]) {
      for (const rightValue of VALUES[right]) {
        const next = { ...base };
        next[left] = leftValue;
        next[right] = rightValue;
        yield next;
      }
    }
  }

  // The triples that carry the shape of a run that went wrong: a
  // judge that said no, with reasons, and the reasons showing.
  for (const rounds of VALUES.rounds) {
    for (const reasons of VALUES.reasons) {
      for (const checks of VALUES.checks) {
        for (const matrix of VALUES.matrix) {
          const next = { ...base };
          next.rounds = rounds;
          next.reasons = reasons;
          next.checks = checks;
          next.matrix = matrix;
          yield next;
        }
      }
    }
  }
}

let count = 0;
const seen = new Set();
for (const state of combos()) {
  // A run that is not reviewed has no rounds, and only a judge that
  // said no has reasons. The message is never asked for such a run.
  if (state.review !== 'reviewed' && state.rounds !== 'none') continue;
  if (state.rounds !== 'notready' && state.reasons !== 0) continue;

  const key = JSON.stringify(state);
  if (seen.has(key)) continue;
  seen.add(key);

  const entry = entryOf(state);
  const name = `sweep-${String(count).padStart(4, '0')}.json`;
  fs.writeFileSync(path.join(folder, name), `${JSON.stringify(entry, null, 2)}\n`);
  count += 1;
}

console.error(`wrote ${count} sweep entries`);
