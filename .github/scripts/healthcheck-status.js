// Builds the public health-check status file (SPEC §CI) from the per-Provider
// results written by the nightly probes in app/build/healthcheck/<provider>.json,
// and from the per-Chaîne ones of the Direct in live-<channel>.json.
// The workflow force-pushes it as healthcheck.json on the orphan `status` branch;
// the app reads it from raw.githubusercontent.com.
//
// CLI:   node .github/scripts/healthcheck-status.js <results-dir> <out-file>
//        env RUN_URL = the Actions run URL
// Tests: node --test .github/scripts/healthcheck-status.test.js .github/scripts/healthcheck-live.test.js

const fs = require('fs');
const path = require('path');

// Every Provider the nightly run must report on: the alert says which one has no
// result. Keep in sync with Probes.all (app/src/healthCheck).
const KNOWN_PROVIDERS = [
  { provider: 'tf1', label: 'TF1+ — Le 20h (anonyme)' },
  { provider: 'francetv', label: 'France TV — france-2 (anonyme)' },
  { provider: 'm6', label: 'M6+ (anonyme)' },
  { provider: 'rmc', label: 'RMC+ — catalogue (anonyme)' },
  { provider: 'arte', label: 'Arte (anonyme)' },
  { provider: 'tv5monde', label: 'TV5MONDE+ (catalogue)' },
];

/** ISO-8601 UTC, second precision. */
function isoSeconds(date) {
  return date.toISOString().replace(/\.\d{3}Z$/, 'Z');
}

/**
 * Pure aggregation. [results] = parsed probe files. A known Provider without a
 * result is left out: a broken build or setup says nothing about it, and the app
 * then shows it as unknown, neither OK nor KO (the alert does report the build).
 * Probes not in [known] are kept, so a new probe shows up even before
 * KNOWN_PROVIDERS is updated. A Provider whose probe could check nothing
 * (`checked: false`, geoblocked from the runner) is left out too.
 */
function buildStatus({ results, generatedAt, runUrl, known = KNOWN_PROVIDERS }) {
  const byName = new Map(results.map(r => [r.provider, r]));
  const names = [...known.map(k => k.provider), ...results.map(r => r.provider)]
    .filter((name, i, all) => all.indexOf(name) === i)
    .filter(name => byName.has(name) && byName.get(name).checked !== false);
  const providers = names.map(name => {
    const r = byName.get(name);
    return {
      provider: name,
      label: r.label ?? name,
      ok: r.ok === true,
      step: r.ok === true ? null : (r.step ?? null),
      error: r.ok === true ? null : (r.error ?? null),
      checkedAt: r.checkedAt ?? generatedAt,
    };
  });
  return { generatedAt, runUrl, providers };
}

/**
 * What the alert reports: the [results], plus a KO at step `build` for each known Provider without
 * one, and for the Gradle run itself when it failed ([outcome], a step outcome of Actions) while no
 * result says why. So the issue never closes on a run that broke. Without any result Gradle stands
 * alone: one outage, not one per Provider.
 */
function alertRows(results, outcome, known = KNOWN_PROVIDERS) {
  const build = (label, error) => ({ label, ok: false, step: 'build', error, detail: null });
  const gradle = outcome !== 'success' && results.every(r => r.ok)
    ? [build('Gradle', `run en échec (${outcome || 'inconnu'}) sans KO de sonde : compilation, setup ou test, voir le run`)]
    : [];
  if (results.length === 0 && gradle.length > 0) return gradle;
  const missing = known.filter(k => !results.some(r => r.provider === k.provider))
    .map(k => build(k.label, 'aucun résultat produit, voir le run'));
  return [...results, ...gradle, ...missing];
}

/**
 * Text from a broadcaster or an exception, on one line of the issue: it cannot mention someone, link
 * an issue, open a link or a tag, nor leave its table cell. The zero-width space breaks `@name`, `#12`
 * and bare addresses, which GitHub reads after the escapes.
 */
function markdown(text) {
  return String(text ?? '')
    .replace(/&/g, '&amp;')
    .replace(/\\/g, '\\\\')
    .replace(/</g, '&lt;')
    .replace(/\[/g, '\\[')
    .replace(/`/g, "'")
    .replace(/\|/g, '\\|')
    .replace(/[@#]|:(?=\/\/)|www(?=\.)/gi, '$&\u200b')
    .replace(/\s*[\r\n]+\s*/g, ' ');
}

/**
 * The `live` array: one line per Chaîne probed in Direct, read by the app to hide the ones that are
 * down (1.1.2 ignores it). A Chaîne without a result, or not checked, is left out, as for a Provider:
 * the app hides nothing without a result.
 */
function buildLive(results, generatedAt) {
  return results.filter(r => r.checked !== false).map(r => ({
    channel: r.channel,
    group: r.group ?? null,
    label: r.label ?? r.channel,
    ok: r.ok === true,
    step: r.ok === true ? null : (r.step ?? null),
    error: r.ok === true ? null : (r.error ?? null),
    checkedAt: r.checkedAt ?? generatedAt,
  }));
}

/**
 * Reads every <provider>.json of [dir]; a missing dir means no result. An
 * unreadable file is skipped: no result for its Provider.
 */
function readResults(dir) {
  return readFiles(dir).filter(r => typeof r?.provider === 'string');
}

/** Same for the live-<channel>.json files, which name a `channel` instead of a `provider`. */
function readLive(dir) {
  return readFiles(dir).filter(r => typeof r?.channel === 'string' && r.provider === undefined);
}

function readFiles(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir)
    .filter(f => f.endsWith('.json'))
    .sort()
    .flatMap(f => {
      try {
        return [JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'))];
      } catch (e) {
        console.warn(`skipping ${f}: ${e.message}`);
        return [];
      }
    });
}

module.exports = { KNOWN_PROVIDERS, buildStatus, buildLive, alertRows, markdown, readResults, readLive, isoSeconds };

if (require.main === module) {
  const [dir, out] = process.argv.slice(2);
  if (!dir || !out) {
    console.error('usage: healthcheck-status.js <results-dir> <out-file>');
    process.exit(2);
  }
  const generatedAt = isoSeconds(new Date());
  const status = buildStatus({
    results: readResults(dir),
    generatedAt,
    runUrl: process.env.RUN_URL ?? null,
  });
  status.live = buildLive(readLive(dir), generatedAt);
  fs.mkdirSync(path.dirname(path.resolve(out)), { recursive: true });
  fs.writeFileSync(out, JSON.stringify(status, null, 2) + '\n');
  console.log(JSON.stringify(status, null, 2));
}
