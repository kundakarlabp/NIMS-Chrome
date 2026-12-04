import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

const manifest = JSON.parse(fs.readFileSync(new URL('../manifest.json', import.meta.url), 'utf8'));
const dashboardBridge = fs.readFileSync(new URL('../src/dashboardBridge.js', import.meta.url), 'utf8');
const sessionBridge = fs.readFileSync(new URL('../src/nimsSessionBridge.js', import.meta.url), 'utf8');
const background = fs.readFileSync(new URL('../src/background.js', import.meta.url), 'utf8');
const processor = fs.readFileSync(new URL('../src/contentScript.js', import.meta.url), 'utf8');

test('manifest contains only dashboard retrieval runtime surfaces', () => {
  assert.equal(manifest.version, '0.6.11');
  assert.equal(manifest.side_panel, undefined);
  assert.equal(manifest.action, undefined);
  const files = manifest.content_scripts.flatMap(entry => entry.js || []);
  assert.equal(files.some(path => /manualAnalysis|sidepanel/i.test(path)), false);
  assert.ok(files.includes('src/contentUtils.js'));
  assert.ok(files.includes('src/contentScript.js'));
  assert.ok(files.includes('src/nimsSessionBridge.js'));
  assert.ok(files.includes('src/bulkCaptureMain.js'));
  assert.ok(files.includes('src/nimsUiBridge.js'));
});

test('Chrome match_origin_as_fallback content scripts use wildcard-only paths', () => {
  const fallbackScripts = manifest.content_scripts.filter(script => script.match_origin_as_fallback);
  assert.equal(fallbackScripts.length, 2);
  for (const entry of fallbackScripts) {
    assert.equal(entry.all_frames, true);
    assert.deepEqual(entry.matches, ['https://nimsts.edu.in/*', 'https://www.nimsts.edu.in/*']);
    assert.ok(entry.matches.every(pattern => /^https:\/\/[^/]+\/\*$/.test(pattern)),
      'Chrome requires /*, not a subdirectory, when match_origin_as_fallback is enabled');
  }
  const dashboard = manifest.content_scripts.find(entry => entry.js.includes('src/dashboardBridge.js'));
  assert.ok(dashboard);
  assert.equal(Boolean(dashboard.match_origin_as_fallback), false);
});

test('dashboard origin is explicitly bridged', () => {
  const target = 'https://nims-results-cockpit-ne5nig.v2.appdeploy.ai/*';
  assert.ok(manifest.host_permissions.includes(target));
  const dashboardScript = manifest.content_scripts.find(entry => entry.matches.includes(target));
  assert.deepEqual(dashboardScript.js, ['src/dashboardBridge.js']);
});

test('dashboard bridge preserves manual login and CR fetch contracts', () => {
  for (const token of [
    'KBP_NIMS_PING',
    'KBP_NIMS_STATUS_REQUEST',
    'KBP_NIMS_LOGIN_REQUEST',
    'KBP_NIMS_FETCH_REQUEST',
    'KBP_NIMS_BULK_RESULTS',
    'KBP_NIMS_HELPER_STATUS_REQUEST',
    'KBP_NIMS_HELPER_SAVE_REQUEST'
  ]) {
    assert.match(dashboardBridge + background, new RegExp(token));
  }
  assert.match(dashboardBridge, /chrome\.runtime\.getManifest\(\)\.version/);
  assert.match(dashboardBridge, /requestId/);
  assert.match(background, /KBP_NIMS_RETRIEVAL_STAGE/);
});

test('structured NIMS API is primary, reportList REST second and verified browser path final', () => {
  const start = background.indexOf('async function fetchCrForDashboard(rawCrNo, sender, rawRequestId)');
  const body = background.slice(start);
  assert.ok(start >= 0);
  assert.ok(body.indexOf('ensureDashboardWorkerTab()') >= 0);
  assert.ok(body.indexOf('tryBulkApiForDashboard(workerTabId, crNo)') >= 0);
  assert.ok(body.indexOf('tryRestApiForDashboard(crNo)') >= 0);
  assert.ok(body.indexOf('tryBulkApiForDashboard(workerTabId, crNo)') < body.indexOf('tryRestApiForDashboard(crNo)'));
  assert.ok(body.indexOf('tryRestApiForDashboard(crNo)') < body.indexOf('fetchCrForDashboardLegacy(crNo)'));
  assert.match(body, /KBP_NIMS_SOURCE_FALLBACK/);
  assert.match(body, /authenticated_browser_fallback/);
});

test('browser fallback uses the previously validated bridge processor', () => {
  assert.match(background, /NIMS_BRIDGE_RUN_SUMMARY/);
  assert.match(sessionBridge, /NIMS_BRIDGE_RUN_SUMMARY/);
  assert.match(processor, /runSummary/);
  assert.match(processor, /NIMS_FETCH_REPORT_DIRECT/);
  assert.match(processor, /NIMS_HELPER_PARSE_REPORT/);
});

test('identity mismatch fails closed before fallback', () => {
  const start = background.indexOf('const bulk = await tryBulkApiForDashboard(workerTabId, crNo);');
  const end = background.indexOf('await pushDashboardEvent("KBP_NIMS_BULK_RESULTS"', start);
  const body = background.slice(start, end);
  assert.ok(body.indexOf('NIMS_IDENTITY_MISMATCH') >= 0);
  assert.ok(body.indexOf('NIMS_IDENTITY_MISMATCH') < body.indexOf('KBP_NIMS_SOURCE_FALLBACK'));
});

test('credentials and CAPTCHA are never collected by the bridge', () => {
  assert.match(sessionBridge, /patcrno/i);
  assert.match(sessionBridge, /SHOWPATDETAILS/);
  assert.doesNotMatch(sessionBridge, /password\s*[:=]/i);
  assert.doesNotMatch(sessionBridge, /captcha\s*[:=]/i);
});

test('legacy visible toolbar is disabled', () => {
  assert.match(processor, /Dashboard-driven only/);
  const start = processor.indexOf('function start()');
  const body = processor.slice(start, processor.indexOf('function scanAndInject', start));
  assert.doesNotMatch(body, /scanAndInject\(\)/);
});

test('logged-out CR fetch opens normal login and preserves automatic resume contract', () => {
  const start = background.indexOf('async function fetchCrForDashboard(rawCrNo, sender, rawRequestId)');
  const body = background.slice(start);
  assert.match(body, /getDashboardSessionStatus\(\)/);
  assert.match(body, /KBP_NIMS_AUTH_REQUIRED/);
  assert.match(body, /pendingAuth:\s*true/);
  assert.match(body, /openDashboardLogin\(sender\)/);
});

test('browser fallback verifies CR identity before parsing results', () => {
  const start = background.indexOf('async function fetchCrForDashboardLegacy(crNo)');
  const end = background.indexOf('async function fetchCrForDashboard(rawCrNo, sender, rawRequestId)', start);
  const body = background.slice(start, end);
  assert.match(body, /returnedCr/);
  assert.match(body, /NIMS_IDENTITY_MISMATCH/);
  assert.match(body, /NIMS_IDENTITY_UNVERIFIED/);
});

test('live bundles carry NIMS provenance for the clinical handoff', () => {
  const start = background.indexOf('function bundleFromParsedReports');
  const end = background.indexOf('async function tryRestApiForDashboard', start);
  const body = background.slice(start, end);
  assert.match(body, /nims-clinical-bundle\/1\.0/);
  assert.match(body, /identityVerified:\s*true/);
  assert.match(body, /provenance:\s*\{ source: "nims" \}/);
});

test('helper API key remains extension-local and is never echoed to the dashboard', () => {
  assert.match(dashboardBridge, /NIMS_GET_HELPER_SETTINGS/);
  assert.match(dashboardBridge, /NIMS_SAVE_HELPER_SETTINGS/);
  assert.match(background, /apiKeyMasked/);
  assert.doesNotMatch(dashboardBridge, /apiKeyMasked:\s*String\(event\.data\.apiKey/);
});

test('runtime scripts compile', () => {
  assert.doesNotThrow(() => new Function(dashboardBridge));
  assert.doesNotThrow(() => new Function(sessionBridge));
  assert.doesNotThrow(() => new Function(background));
  assert.doesNotThrow(() => new Function(processor));
  const bulkCapture = fs.readFileSync(new URL('../src/bulkCaptureMain.js', import.meta.url), 'utf8');
  const bulkUi = fs.readFileSync(new URL('../src/nimsUiBridge.js', import.meta.url), 'utf8');
  const bulkNormalizer = fs.readFileSync(new URL('../src/bulkNormalizer.js', import.meta.url), 'utf8');
  assert.doesNotThrow(() => new Function(bulkCapture));
  assert.doesNotThrow(() => new Function(bulkUi));
  assert.doesNotThrow(() => new Function(bulkNormalizer));
});


test('ChatGPT tools use the existing dashboard and local helper only', () => {
  for (const token of [
    'NIMS_CHATGPT_NEXT',
    'NIMS_CHATGPT_SESSION',
    'NIMS_CHATGPT_AWAITING_AUTH',
    'NIMS_CHATGPT_HEARTBEAT',
    'NIMS_CHATGPT_COMPLETE',
    'NIMS_CHATGPT_REPORT_COMPLETE',
    'NIMS_FETCH_REPORT',
    '127.0.0.1:8765'
  ]) {
    assert.ok((dashboardBridge + background).includes(token), 'Missing bridge contract: ' + token);
  }
  assert.match(background, /isDashboardBridgeSender/);
  assert.match(background, /settings\.mode === "local"/);
  assert.match(dashboardBridge, /identityVerified !== true/);
  assert.match(dashboardBridge, /KBP_NIMS_BULK_RESULTS/);
});

test('ChatGPT bridge never automates NIMS login or CAPTCHA', () => {
  assert.match(dashboardBridge, /NIMS_DASHBOARD_LOGIN/);
  assert.match(dashboardBridge, /NIMS_DASHBOARD_STATUS/);
  assert.match(background, /openDashboardLogin\(sender\)/);
  assert.doesNotMatch(dashboardBridge, /captchaSolver|solveCaptcha|otpValue/i);
});

test('extension does not retain obsolete hosting provider permissions', () => {
  assert.equal(manifest.host_permissions.some(pattern => /railway/i.test(pattern)), false);
  assert.doesNotMatch(background, /Railway/i);
});
