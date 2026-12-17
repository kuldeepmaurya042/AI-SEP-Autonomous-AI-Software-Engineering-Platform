// Browser smoke test of M12 test management. Setup through the API (first admin via UI + MFA,
// sandbox images, model, opt-ins, baseline via a scripted Analyst run, repository, test cases and a
// pytest asset). Then in the UI: the Testing section's cases, a manual result recorded by a
// person holding TESTER, a suite created and run in the real Docker sandbox, coverage and report.
// (Header of the M11 smoke follows for the shared helpers.)
//
// Browser smoke test of M11 orchestration against a running AI-SEP whose provider endpoint is a local
// WireMock simulator of the Anthropic API (no real key is available). Setup through the API: first
// admin (UI setup + MFA), model and price, a model for every agent, ARCHITECT and DEVELOPER for the
// admin, an approval-based project with target scope Architecture + Development, opt-ins, two
// requirements, a questionnaire from a scripted Analyst run, an approved baseline and an imported
// repository. Then in the UI: ask the Orchestrator for a plan, run the pre-flight check, confirm and
// start; the simulator plays the Architect; approve the architecture, the implementation plan and
// the development completion in the Approvals section; read the Architecture section and the
// delivery summary of the limited-scope delivery.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_WIREMOCK=http://127.0.0.1:8099]
//        [AISEP_SHOTS=dir] AISEP_ZIP=<zip of the source> node orchestration-smoke.cjs
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const base = process.env.AISEP_URL || 'http://localhost:8080';
const wiremock = process.env.AISEP_WIREMOCK || 'http://127.0.0.1:8099';
const shots = process.env.AISEP_SHOTS || '.';
const token = fs.readFileSync(process.env.AISEP_BOOTSTRAP_TOKEN_FILE, 'utf8').trim();
const zipBase64 = fs.readFileSync(process.env.AISEP_ZIP).toString('base64');
const adminPw = 'Smoke-' + crypto.randomBytes(9).toString('hex');
const MODEL = 'vendor-model-9';

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

const ev = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`;
const start = () => ev('message_start', { type: 'message_start', message: { id: 'msg_s', type: 'message', role: 'assistant', model: MODEL,
  content: [], usage: { input_tokens: 900, output_tokens: 1 } } });
const end = (r) => ev('message_delta', { type: 'message_delta', delta: { stop_reason: r, stop_sequence: null }, usage: { output_tokens: 150 } })
  + ev('message_stop', { type: 'message_stop' });
const text = (i, t) => ev('content_block_start', { type: 'content_block_start', index: i, content_block: { type: 'text', text: '' } })
  + ev('content_block_delta', { type: 'content_block_delta', index: i, delta: { type: 'text_delta', text: t } })
  + ev('content_block_stop', { type: 'content_block_stop', index: i });
const tool = (i, id, name, input) => ev('content_block_start', { type: 'content_block_start', index: i,
  content_block: { type: 'tool_use', id, name, input: {} } })
  + ev('content_block_delta', { type: 'content_block_delta', index: i, delta: { type: 'input_json_delta', partial_json: JSON.stringify(input) } })
  + ev('content_block_stop', { type: 'content_block_stop', index: i });
const toolTurn = (...calls) => start() + text(0, 'Working on it.') + calls.map((c, i) => tool(i + 1, ...c)).join('') + end('tool_use');
const finalTurn = (t) => start() + text(0, t) + end('end_turn');

async function script(streams) {
  await fetch(`${wiremock}/__admin/mappings/reset`, { method: 'POST' });
  const scenario = 'orc-' + crypto.randomUUID();
  for (let i = 0; i < streams.length; i++) {
    const r = await fetch(`${wiremock}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
      scenarioName: scenario, requiredScenarioState: i === 0 ? 'Started' : `step${i}`, newScenarioState: `step${i + 1}`,
      request: { method: 'POST', url: '/v1/messages' },
      response: { status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: streams[i] } }) });
    if (r.status !== 201) throw new Error('WireMock mapping ' + r.status);
  }
  await fetch(`${wiremock}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
    request: { method: 'GET', urlPattern: '/v1/models/.*' },
    response: { status: 200, headers: { 'Content-Type': 'application/json' },
      jsonBody: { type: 'model', id: MODEL, display_name: 'Vendor Model 9', created_at: '2026-07-24T00:00:00Z',
        max_input_tokens: 300000, max_tokens: 32000 } } }) });
}

const coverage = [
  ...['MISSING', 'AMBIGUOUS', 'CONTRADICTORY', 'TECHNOLOGY', 'INFRASTRUCTURE', 'DATABASE', 'SECURITY', 'INTEGRATION', 'PERFORMANCE',
    'ACCEPTANCE_CRITERIA', 'OPERATIONAL', 'BACKUP_RECOVERY'].map((item) => ({ item, status: 'COVERED', note: '' })),
  ...['ARCHITECTURE', 'TESTABILITY', 'SECURITY', 'OPERATIONS'].map((item) => ({ item, status: 'COVERED', note: '' })),
];

(async () => {
  const browser = await chromium.launch();
  const page = await (await browser.newContext()).newPage();
  const step = (m) => console.log('STEP', m);
  await script([]);
  await page.goto(base + '/setup');
  await page.getByLabel('Setup token').fill(token);
  await page.getByLabel('Username').fill('admin');
  await page.getByLabel('E-mail').fill('admin@example.test');
  await page.getByLabel('Display name').fill('Smoke Admin');
  await page.getByLabel('Password').fill(adminPw);
  await page.getByRole('button', { name: 'Create administrator' }).click();
  await page.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  await page.getByLabel('Username or e-mail').fill('admin');
  await page.getByLabel('Password').fill(adminPw);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await page.getByText('Or enter this key manually').waitFor();
  await page.getByLabel('6-digit code').fill(totp((await page.locator('code').textContent()).trim()));
  await page.getByRole('button', { name: 'Turn on' }).click();
  await page.getByRole('button', { name: 'I have saved them' }).click();
  step('signed in');

  const call = (method, url, body, headers) => page.evaluate(async ([m, u, b, h]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf), ...(h || {}) },
      body: b ? JSON.stringify(b) : undefined });
    return { status: r.status, body: await r.json().catch(() => null) };
  }, [method, url, body, headers]);
  const must = (label, r, ...ok) => { if (!ok.includes(r.status)) throw new Error(`${label}: ${r.status} ${JSON.stringify(r.body)}`); return r.body; };

  for (const [name, ref, purpose] of [['shell', 'aisep/base:noble', 'TEST'], ['python', 'aisep/python:1', 'RUNTIME']]) {
    must('image ' + name, await call('POST', '/api/v1/admin/sandbox-images', { name, reference: ref, purpose, description: name }), 201);
  }
  must('model', await call('POST', '/api/v1/admin/ai/models', { modelId: MODEL, displayName: 'Vendor Model 9' }), 200, 201);
  must('price', await call('POST', '/api/v1/admin/ai/prices', { modelId: MODEL, inputPerMtok: 3, outputPerMtok: 15, cacheWritePerMtok: 3.75,
    cacheReadPerMtok: 0.3 }), 200, 201);
  const v = must('versions', await call('GET', '/api/v1/admin/ai/agents/REQUIREMENTS_ANALYST/versions'), 200)[0];
  must('analyst model', await call('POST', '/api/v1/admin/ai/agents/REQUIREMENTS_ANALYST/versions', { systemPrompt: v.systemPrompt,
    allowedTools: v.allowedTools, modelId: MODEL, maxSteps: 30, maxOutputTokens: 4000, turnTimeoutSeconds: 120, notes: 'smoke', activate: true }), 201);
  const me = must('me', await call('GET', '/api/v1/auth/me'), 200).user;
  for (const c of ['TESTER', 'DEVELOPER']) {
    must('capability ' + c, await call('PUT', `/api/v1/admin/users/${me.id}/capabilities/${c}`, { reason: 'smoke' }), 200);
  }
  const project = must('project', await call('POST', '/api/v1/projects', { name: 'Coffee shop', autonomyMode: 'AUTONOMOUS', repositoryMode: 'LOCAL' }), 201);
  const pid = project.id;
  must('settings', await call('PUT', `/api/v1/projects/${pid}/settings`, { targetScope: ['DEVELOPMENT', 'TESTING'],
    buildCommands: [], testCommands: ['bash run-tests.sh'], cycleLimit: 3 }, { 'If-Match': `"${project.settings.version}"` }), 200);
  const disclosure = must('optins', await call('GET', `/api/v1/projects/${pid}/optins`), 200).currentDisclosure.version;
  const req = must('optin', await call('POST', `/api/v1/projects/${pid}/optins/REQ_DOCS/request`, { disclosureVersion: disclosure }), 200, 201);
  must('approve', await call('POST', `/api/v1/admin/optin-requests/${req.optInId}/approve`, { disclosureVersion: disclosure }), 200);
  must('document', await call('POST', `/api/v1/projects/${pid}/documents/text`, { title: 'Vision', markdown: '# Ordering\n\nOrder ahead.' }), 201);
  await script([toolTurn(['q1', 'submit_questionnaire', { coverage, questions: [] }]), finalTurn('Nothing to ask.')]);
  const analysis = must('analysis', await call('POST', `/api/v1/projects/${pid}/analysis`, { mode: 'EXTRACT' }, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  for (let i = 0; i < 60; i++) {
    const s = must('session', await call('GET', `/api/v1/agent-sessions/${analysis.sessionId}`), 200);
    if (!['QUEUED', 'RUNNING'].includes(s.status)) break;
    await page.waitForTimeout(500);
  }
  for (const [type, text] of [['FUNCTIONAL', 'Customers can add coffee to the cart.'], ['FUNCTIONAL', 'The cart shows the total.'],
    ['NON_FUNCTIONAL', '95% of cart updates answer within 300 ms.']]) {
    must('requirement', await call('POST', `/api/v1/projects/${pid}/requirements`, { type, text, priority: 'MUST',
      acceptanceCriteria: 'Given a customer, when they act, then it works' }), 201);
  }
  const draft = must('baseline', await call('POST', `/api/v1/projects/${pid}/baseline-draft`, { summary: 'Release 1' }), 200, 201);
  must('decision', await call('POST', `/api/v1/approvals/${draft.approvalId}/decision`, { decision: 'APPROVED' }), 200);
  const imported = await page.evaluate(async ([u, b64]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
    const r = await fetch(u, { method: 'POST', credentials: 'same-origin', body: bytes,
      headers: { 'Content-Type': 'application/octet-stream', 'X-XSRF-TOKEN': decodeURIComponent(csrf) } });
    return r.status;
  }, [`/api/v1/projects/${pid}/repository/import?kind=ZIP&name=src.zip`, zipBase64]);
  console.log('IMPORT', imported);
  const tc = (title, category, mode, reqs) => ({ title, requirementKeys: reqs, category, objective: title, steps: ['Open the cart', 'Check'],
    expected: 'As described', executionMode: mode, tags: mode === 'AUTOMATED' ? ['cart'] : [] });
  for (const c of [tc('Add coffee to the cart', 'POSITIVE', 'AUTOMATED', ['FR-001']), tc('Cart total', 'BOUNDARY', 'AUTOMATED', ['FR-002']),
    tc('Total shown on a phone', 'COMPATIBILITY', 'MANUAL', ['FR-002'])]) {
    must('case', await call('POST', `/api/v1/projects/${pid}/test-cases`, c), 201);
  }
  must('asset', await call('PUT', `/api/v1/projects/${pid}/test-assets/content?path=tests/test_cart.py`, { content:
    "import pytest\n\n@pytest.mark.parametrize('c', ['AISEP-TC-0001'])\ndef test_add(c):\n    assert ['coffee'] == ['coffee']\n\n"
    + "@pytest.mark.parametrize('c', ['AISEP-TC-0002'])\ndef test_total(c):\n    assert 2 * 3.5 == 7.5, 'total was 7.0, expected 7.5'\n", expectedVersion: 0 }), 200);
  step('project ready');

  await page.goto(`${base}/projects/${pid}/testing`);
  const cases = page.getByRole('table', { name: 'Test cases' });
  await cases.waitFor();
  console.log('CASES', (await cases.locator('tbody tr').allTextContents()).join(' | '));
  await page.getByText('Total shown on a phone').click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('Environment').fill('Safari on iPhone 16');
  await dialog.getByLabel('Actual result').fill('Total shown correctly');
  await dialog.getByRole('button', { name: 'Record result' }).click();
  await dialog.getByRole('table', { name: 'Executions' }).waitFor();
  console.log('MANUAL', (await dialog.getByRole('table', { name: 'Executions' }).locator('tbody tr').first().textContent()).trim());
  await page.screenshot({ path: `${shots}/m12-01-manual-result.png`, fullPage: true });
  await dialog.getByRole('button', { name: 'Close' }).click();

  await page.getByRole('tab', { name: 'Suites and runs' }).click();
  await page.getByLabel('Suite name').fill('Cart regression');
  await page.getByLabel('Tags (comma-separated)').fill('cart');
  await page.getByRole('button', { name: 'Add suite' }).click();
  await page.getByRole('button', { name: 'Run TS-01' }).click();
  await page.getByRole('table', { name: 'Suite runs' }).getByText(/1 pass · 1 fail/).waitFor({ timeout: 120000 });
  console.log('RUN', (await page.getByRole('table', { name: 'Suite runs' }).locator('tbody tr').first().textContent()).trim());
  await page.screenshot({ path: `${shots}/m12-02-suite-run.png`, fullPage: true });

  await page.getByRole('tab', { name: 'Coverage' }).click();
  await page.getByRole('table', { name: 'Requirement coverage' }).waitFor();
  console.log('COVERAGE', (await page.getByRole('table', { name: 'Requirement coverage' }).locator('tbody tr').allTextContents()).join(' | '));
  await page.screenshot({ path: `${shots}/m12-03-coverage.png`, fullPage: true });
  await page.getByRole('tab', { name: 'Report' }).click();
  await page.getByText(/stored execution/).waitFor();
  console.log('REPORT', (await page.getByLabel('Test report').textContent()).slice(0, 400));
  await page.screenshot({ path: `${shots}/m12-04-report.png`, fullPage: true });
  await page.getByRole('tab', { name: 'Cases' }).click();
  await page.getByRole('table', { name: 'Test cases' }).getByText('fail · Automated').waitFor();
  await page.screenshot({ path: `${shots}/m12-05-cases.png`, fullPage: true });
  console.log('CASES AFTER', (await page.getByRole('table', { name: 'Test cases' }).locator('tbody tr').allTextContents()).join(' | '));
  await browser.close();
  console.log('DONE');
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
