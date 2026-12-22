// The Direct in the nightly health-check: the `live` array of healthcheck.json, and what the
// workflow's alert step says about a Chaîne that is down (its script is read from the YAML).
// Run: node --test .github/scripts/healthcheck-live.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { KNOWN_PROVIDERS, alertRows, buildLive, markdown, readLive, readResults } = require('./healthcheck-status.js');

const NOW = '2026-12-23T02:14:03Z';
const RUN = 'https://github.com/ouro84/replaybox/actions/runs/1';
const ROOT = path.join(__dirname, '..', '..');

const chaine = (id, group, name) => ({
  channel: id, group, label: `Direct — ${name}`, ok: true, step: null, error: null, detail: 'resolved',
  checkedAt: '2026-12-23T02:13:30Z',
});
const down = (result, step, error) => ({ ...result, ok: false, step, error, detail: null });

const PROVIDERS = KNOWN_PROVIDERS.map(known => ({
  ...known, ok: true, step: null, error: null, detail: 'resolved', checkedAt: '2026-12-23T02:13:00Z',
}));
// `tf1` and `m6` are a Provider and a Chaîne at once: the two must never be mixed up.
const LIVE = [
  chaine('france-2', 'francetv', 'France 2'),
  down(chaine('france-3', 'francetv', 'France 3'), 'liveStream', 'FtvHttpException: HTTP 500 for https://k7.ftven.fr/…'),
  chaine('lci', 'tf1', 'LCI'),
  chaine('m6', 'm6', 'M6'),
  down(chaine('tf1', 'tf1', 'TF1'), 'liveChannels', 'IllegalStateException: no longer listed'),
];

/** The files the probes leave, as the workflow finds them. */
function resultsDir(results) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'healthcheck-live-'));
  const dir = path.join(root, 'app', 'build', 'healthcheck');
  fs.mkdirSync(dir, { recursive: true });
  for (const r of results) {
    fs.writeFileSync(path.join(dir, `${r.provider ?? `live-${r.channel}`}.json`), JSON.stringify(r));
  }
  return { root, dir };
}

test('one line per Chaîne, detail dropped, checkedAt falls back to generatedAt', () => {
  const { checkedAt, ...undated } = LIVE[1];
  assert.deepEqual(buildLive([LIVE[0], undated], NOW), [
    { channel: 'france-2', group: 'francetv', label: 'Direct — France 2', ok: true, step: null, error: null,
      checkedAt: '2026-12-23T02:13:30Z' },
    { channel: 'france-3', group: 'francetv', label: 'Direct — France 3', ok: false, step: 'liveStream',
      error: 'FtvHttpException: HTTP 500 for https://k7.ftven.fr/…', checkedAt: NOW },
  ]);
});

test('Provider and Chaîne files are read apart, unreadable ones skipped', () => {
  const { dir } = resultsDir([...PROVIDERS, ...LIVE]);
  fs.writeFileSync(path.join(dir, 'live-lci.json'), '{ truncated');
  assert.deepEqual(readLive(dir).map(r => r.channel), ['france-2', 'france-3', 'm6', 'tf1']);
  assert.deepEqual(readResults(dir).map(r => r.provider), PROVIDERS.map(r => r.provider).sort());
  assert.deepEqual(readLive(path.join(dir, 'missing')), []);
});

function publish(results) {
  const { root, dir } = resultsDir(results);
  const out = path.join(root, 'healthcheck.json');
  execFileSync(process.execPath, [path.join(__dirname, 'healthcheck-status.js'), dir, out],
    { env: { ...process.env, RUN_URL: RUN }, stdio: 'pipe' });
  return JSON.parse(fs.readFileSync(out, 'utf8'));
}

test('the published file: live beside providers, no Provider KO for a Chaîne down', () => {
  const status = publish([...PROVIDERS, ...LIVE]);
  assert.deepEqual(Object.keys(status), ['generatedAt', 'runUrl', 'providers', 'live']);
  assert.ok(status.providers.every(p => p.ok));
  assert.deepEqual(status.live.filter(c => !c.ok).map(c => c.channel), ['france-3', 'tf1']);
});

test('the fixture the app is tested on is what the script publishes', () => {
  const file = path.join(ROOT, 'app/src/test/resources/fixtures/healthcheck_status_live.json');
  const fixture = JSON.parse(fs.readFileSync(file, 'utf8'));
  assert.deepEqual(publish([...PROVIDERS, ...LIVE]).live, fixture.live);
});

// A broken build says nothing about a Provider nor a Chaîne (2026-12-22: Maven Central answered 429).
test('build failure: nothing is published KO, the fixture of the 1.1.2 test included', () => {
  const status = publish([]);
  assert.deepEqual([status.providers, status.live], [[], []]);
  const file = path.join(ROOT, 'app/src/test/resources/fixtures/healthcheck_status_build_broken.json');
  const fixture = JSON.parse(fs.readFileSync(file, 'utf8'));
  assert.deepEqual({ ...status, generatedAt: fixture.generatedAt }, fixture);
});

test('a Chaîne that was not checked is left out of live', () => {
  const live = buildLive([LIVE[0], { ...LIVE[2], checked: false }], NOW);
  assert.deepEqual(live.map(c => c.channel), ['france-2']);
});

/** The alert step's own script, taken out of the workflow. */
function alertScript() {
  const lines = fs.readFileSync(path.join(ROOT, '.github/workflows/healthcheck.yml'), 'utf8').split(/\r?\n/);
  const start = lines.findIndex(l => /^\s*script: \|$/.test(l));
  assert.ok(start > 0, 'no script in healthcheck.yml');
  const indent = lines[start].search(/\S/);
  const rest = lines.slice(start + 1);
  const end = rest.findIndex(l => l.trim() !== '' && l.search(/\S/) <= indent);
  return rest.slice(0, end).join('\n');
}

/** Runs the alert step on [results] against a GitHub that only records; [open] = an alert is open. */
async function alert(results, { open, outcome = results.every(r => r.ok) ? 'success' : 'failure', truncated }) {
  const { root, dir } = resultsDir(results);
  if (truncated) fs.writeFileSync(path.join(dir, truncated), '{ truncated');
  const calls = [];
  calls.warnings = [];
  const record = name => async args => { calls.push({ ...args, name }); return { data: { number: 9 } }; };
  const issues = Object.fromEntries(
    ['listForRepo', 'createLabel', 'createComment', 'create', 'update'].map(name => [name, record(name)]));
  const github = {
    paginate: async () => (open ? [{ number: 7, title: 'health-check KO' }] : []),
    rest: { issues },
  };
  const context = { serverUrl: 'https://github.com', repo: { owner: 'o', repo: 'r' }, runId: 1 };
  const AsyncFunction = (async () => {}).constructor;
  const cwd = process.cwd();
  process.chdir(root);
  Object.assign(process.env, { RUN_OUTCOME: outcome, GITHUB_WORKSPACE: ROOT });
  try {
    await new AsyncFunction('require', 'github', 'context', 'core', alertScript())(
      require, github, context, { notice() {}, warning: text => calls.warnings.push(text) });
  } finally {
    process.chdir(cwd);
  }
  return Object.assign(calls.filter(c => c.name !== 'createLabel'), { warnings: calls.warnings });
}

test('alert: a Chaîne down opens the issue and is named, no Provider is said KO', async () => {
  const calls = await alert([...PROVIDERS, ...LIVE], { open: false });
  assert.deepEqual(calls.map(c => c.name), ['create']);
  assert.equal(calls[0].title, 'health-check KO');
  const heading = calls[0].body.split('\n').find(l => l.startsWith('### '));
  assert.match(heading, /KO : Direct — France 3 à l'étape `liveStream`, Direct — TF1 à l'étape `liveChannels`$/);
  assert.match(calls[0].body, /\| France TV — france-2 \(anonyme\) \| OK \|/);
  assert.match(calls[0].body, /\| Direct — France 3 \| \*\*KO\*\* \| `liveStream` \|/);
});

test('alert: a Chaîne down comments the issue already open', async () => {
  const calls = await alert([...PROVIDERS, ...LIVE], { open: true });
  assert.deepEqual(calls.map(c => [c.name, c.issue_number]), [['createComment', 7]]);
  assert.match(calls[0].body, /Direct — France 3/);
});

test('alert: all well closes the issue, for the Direct too', async () => {
  const well = LIVE.map(r => ({ ...r, ok: true, step: null, error: null }));
  const calls = await alert([...PROVIDERS, ...well], { open: true });
  assert.deepEqual(calls.map(c => c.name), ['createComment', 'update']);
  assert.match(calls[0].body, /rétabli, tous les Providers et le Direct sont OK/);
  assert.equal(calls[1].state, 'closed');
  assert.equal((await alert([...PROVIDERS, ...well], { open: false })).length, 0);
});

const WELL = [...PROVIDERS, ...LIVE.map(r => ({ ...r, ok: true, step: null, error: null }))];

test('alert: a failed run without any KO is said, and never closes the issue', async () => {
  const calls = await alert(WELL, { open: true, outcome: 'failure' });
  assert.deepEqual(calls.map(c => c.name), ['createComment']);
  assert.match(calls[0].body, /KO : Gradle à l'étape `build`$/m);
  // Skipped too: a setup step failed before it.
  assert.equal((await alert([], { open: false, outcome: 'skipped' }))[0].name, 'create');
});

test('alert: a known Provider without a result is KO, a truncated file included', async () => {
  const [missing] = PROVIDERS;
  const results = WELL.filter(r => r !== missing);
  for (const truncated of [undefined, `${missing.provider}.json`]) {
    const calls = await alert(results, { open: true, outcome: 'success', truncated });
    assert.deepEqual(calls.map(c => c.name), ['createComment']);
    assert.ok(calls[0].body.includes(`KO : ${missing.label} à l'étape \`build\``), calls[0].body);
  }
});

test('alert rows: the results, then what is missing', () => {
  assert.deepEqual(alertRows(WELL, 'success'), WELL);
  assert.deepEqual(alertRows([...PROVIDERS, ...LIVE], 'failure'), [...PROVIDERS, ...LIVE]);
  const none = alertRows([], 'failure');
  assert.deepEqual(none.map(r => [r.label, r.ok, r.step]), [['Gradle', false, 'build']]);
  assert.deepEqual(alertRows([], 'success').map(r => r.label), PROVIDERS.map(p => p.label));
  assert.deepEqual(alertRows(LIVE.slice(0, 1), 'failure').map(r => r.label),
    [LIVE[0].label, 'Gradle', ...PROVIDERS.map(p => p.label)]);
});

test('alert: what was not checked is said so when the issue closes', async () => {
  const results = WELL.map(r => (r.channel === 'lci' ? { ...r, checked: false } : r));
  const calls = await alert(results, { open: true });
  const [comment, close] = calls;
  assert.equal(close.state, 'closed');
  assert.match(comment.body, /\| Direct — LCI \| non vérifié \|/);
  assert.match(comment.body, /^### \S+ — aucun KO, mais non vérifié : Direct — LCI$/m);
  assert.doesNotMatch(comment.body, /tous les Providers|rétabli/);
  // Said on a quiet run too: no issue would tell that it is refused every night.
  const quiet = await alert(results, { open: false });
  assert.deepEqual([quiet.length, quiet.warnings], [0, ['Non vérifié : Direct — LCI']]);
  assert.deepEqual((await alert(WELL, { open: false })).warnings, []);
});

test('text of a broadcaster cannot mention, link or format in the issue', async () => {
  assert.equal(markdown('a|b\r\nc'), 'a\\|b c');
  assert.equal(markdown('@me #12 <b> [x](y) `z` \\ &#64;me'),
    '@\u200bme #\u200b12 &lt;b> \\[x](y) \'z\' \\\\ &amp;#\u200b64;me');
  assert.equal(markdown('https://a.fr WWW.b.fr'), 'https:\u200b//a.fr WWW\u200b.b.fr');
  assert.equal(markdown(null), '');
  const bad = down(LIVE[0], 'liveStream', 'IOException: @ouro84 see #1 <img src=x>');
  const [created] = await alert([...PROVIDERS, bad], { open: false });
  assert.doesNotMatch(created.body, /@ouro84|#1 |<img/);
});
