// Run: node --test .github/scripts/healthcheck-status.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { buildStatus, readResults, isoSeconds, KNOWN_PROVIDERS } = require('./healthcheck-status.js');

const NOW = '2026-11-07T02:14:03Z';
const RUN = 'https://github.com/ouro84/replaybox/actions/runs/1';

const tf1Ok = {
  provider: 'tf1', label: 'TF1+ — Le 20h (anonyme)', ok: true, step: null, error: null,
  detail: 'resolved', checkedAt: '2026-11-07T02:13:00Z',
};
const ftvKo = {
  provider: 'francetv', label: 'France TV — france-2 (anonyme)', ok: false, step: 'signature',
  error: 'IllegalStateException: no exp', detail: null, checkedAt: '2026-11-07T02:13:30Z',
};
const m6Ok = {
  provider: 'm6', label: 'M6+ (anonyme)', ok: true, step: null, error: null,
  detail: 'resolved', checkedAt: '2026-11-07T02:13:45Z',
};
const arteOk = {
  provider: 'arte', label: 'Arte (anonyme)', ok: true, step: null, error: null, detail: 'x', checkedAt: '2026-11-07T02:13:50Z',
};

test('all probes reported: one entry each, in known order, detail dropped', () => {
  const status = buildStatus({ results: [arteOk, m6Ok, ftvKo, tf1Ok], generatedAt: NOW, runUrl: RUN });
  assert.deepEqual(status, {
    generatedAt: NOW,
    runUrl: RUN,
    providers: [
      { provider: 'tf1', label: 'TF1+ — Le 20h (anonyme)', ok: true, step: null, error: null,
        checkedAt: '2026-11-07T02:13:00Z' },
      { provider: 'francetv', label: 'France TV — france-2 (anonyme)', ok: false, step: 'signature',
        error: 'IllegalStateException: no exp', checkedAt: '2026-11-07T02:13:30Z' },
      { provider: 'm6', label: 'M6+ (anonyme)', ok: true, step: null, error: null,
        checkedAt: '2026-11-07T02:13:45Z' },
      { provider: 'arte', label: 'Arte (anonyme)', ok: true, step: null, error: null,
        checkedAt: '2026-11-07T02:13:50Z' },
    ],
  });
});

test('known Providers mirror Probes.all: tf1, francetv, m6, rmc, arte, tv5monde', () => {
  assert.deepEqual(KNOWN_PROVIDERS.map(k => k.provider), ['tf1', 'francetv', 'm6', 'rmc', 'arte', 'tv5monde']);
});

test('a Provider without a result (broken build, partial run) is left out, never KO', () => {
  assert.deepEqual(buildStatus({ results: [], generatedAt: NOW, runUrl: RUN }).providers, []);
  const status = buildStatus({ results: [tf1Ok], generatedAt: NOW, runUrl: RUN });
  assert.deepEqual(status.providers.map(p => [p.provider, p.ok]), [['tf1', true]]);
});

test('a Provider its probe could not check is left out, neither OK nor KO', () => {
  const status = buildStatus({ results: [tf1Ok, ftvKo, { ...m6Ok, checked: false }], generatedAt: NOW, runUrl: RUN });
  assert.deepEqual(status.providers.map(p => p.provider), ['tf1', 'francetv']);
});

test('an unknown probe (added before KNOWN_PROVIDERS is updated) is kept', () => {
  const next = { provider: 'next', label: 'Next', ok: true, step: null, error: null, checkedAt: NOW };
  const status = buildStatus({ results: [tf1Ok, ftvKo, m6Ok, arteOk, next], generatedAt: NOW, runUrl: RUN });
  assert.deepEqual(status.providers.map(p => p.provider), ['tf1', 'francetv', 'm6', 'arte', 'next']);
});

test('a probe file without checkedAt falls back to generatedAt', () => {
  const { checkedAt, ...old } = tf1Ok;
  const status = buildStatus({ results: [old, ftvKo], generatedAt: NOW, runUrl: RUN });
  assert.equal(status.providers[0].checkedAt, NOW);
});

test('readResults: missing dir is empty, unreadable files are skipped', () => {
  assert.deepEqual(readResults(path.join(os.tmpdir(), 'no-such-healthcheck-dir')), []);
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'healthcheck-'));
  fs.writeFileSync(path.join(dir, 'tf1.json'), JSON.stringify(tf1Ok));
  fs.writeFileSync(path.join(dir, 'francetv.json'), '{ truncated');
  fs.writeFileSync(path.join(dir, 'notes.txt'), 'ignored');
  assert.deepEqual(readResults(dir), [tf1Ok]);
});

test('isoSeconds: UTC, no milliseconds', () => {
  assert.equal(isoSeconds(new Date(Date.UTC(2026, 10, 7, 2, 14, 3, 456))), NOW);
});
