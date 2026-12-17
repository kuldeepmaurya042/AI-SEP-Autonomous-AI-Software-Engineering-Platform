// Browser smoke test of M13 defects against a running AI-SEP (Anthropic simulated by WireMock for the
// Analyst run that produces the questionnaire). Setup through the API as in the M12 smoke, with a
// BUILD image and an "echo built" build command. Then in the UI: a failed manual execution, a defect
// raised from it (pre-filled and linked), triage and the Developer's steps up to FIXED with the
// repository commit, a real sandbox build that moves the defect to RETEST, a passing re-execution and
// closure, and the CSV export.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_WIREMOCK=http://127.0.0.1:8099]
//        [AISEP_SHOTS=dir] AISEP_ZIP=<zip of the source> node defects-smoke.cjs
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

  for (const [name, ref, purpose] of [['shell', 'aisep/base:noble', 'BUILD']]) {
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
  const project = must('project', await call('POST', '/api/v1/projects', { name: 'Coffee defects', autonomyMode: 'AUTONOMOUS', repositoryMode: 'LOCAL' }), 201);
  const pid = project.id;
  must('settings', await call('PUT', `/api/v1/projects/${pid}/settings`, { targetScope: ['DEVELOPMENT', 'TESTING'],
    buildCommands: ['echo built'], testCommands: [], cycleLimit: 3 }, { 'If-Match': `"${project.settings.version}"` }), 200);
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
  must('case', await call('POST', `/api/v1/projects/${pid}/test-cases`, { title: 'Cart total with two coffees',
    requirementKeys: ['FR-002'], category: 'BOUNDARY', objective: 'Total of two items', steps: ['Add two coffees', 'Read the total'],
    expected: 'Total is 7.00', executionMode: 'MANUAL', tags: [] }), 201);
  step('project ready');

  // A failed manual execution and a defect raised from it.
  await page.goto(`${base}/projects/${pid}/testing`);
  await page.getByText('Cart total with two coffees').click();
  let dialog = page.getByRole('dialog');
  await dialog.getByRole('combobox', { name: 'Result' }).click();
  await page.getByRole('option', { name: 'fail' }).click();
  await dialog.getByLabel('Environment').fill('Firefox 140');
  await dialog.getByLabel('Actual result').fill('Total is 7.50');
  await dialog.getByRole('button', { name: 'Record result' }).click();
  await dialog.getByRole('button', { name: 'Raise defect' }).click();
  const raise = page.getByRole('dialog', { name: 'Raise a defect from this execution' });
  await raise.getByRole('combobox', { name: 'Severity' }).click();
  await page.getByRole('option', { name: 'high' }).click();
  await raise.getByRole('button', { name: 'Raise' }).click();
  await dialog.getByText(/Raised DEF-0001/).waitFor();
  await page.screenshot({ path: `${shots}/m13-01-raised-from-execution.png`, fullPage: true });
  await dialog.getByRole('button', { name: 'Close' }).click();
  step('raised');

  // Triage and the Developer's steps.
  await page.goto(`${base}/projects/${pid}/defects`);
  const table = page.getByRole('table', { name: 'Defects' });
  await table.waitFor();
  console.log('LIST', (await table.locator('tbody tr').allTextContents()).join(' | '));
  await page.getByText(/TC-0001 fails/).click();
  dialog = page.getByRole('dialog');
  await dialog.getByRole('table', { name: 'Links' }).waitFor();
  console.log('LINKS', (await dialog.getByRole('table', { name: 'Links' }).locator('tr').allTextContents()).join(' | '));
  const move = async (label, fill) => {
    await dialog.getByRole('button', { name: label, exact: true }).click();
    if (fill) await fill();
    await dialog.getByRole('button', { name: 'Confirm' }).click();
    await dialog.getByRole('table', { name: 'History' }).getByText(label).first().waitFor();
  };
  await move('Assigned', async () => {
    await dialog.getByRole('combobox', { name: 'Assignee' }).click();
    await page.getByRole('option', { name: /Smoke Admin/ }).click();
  });
  await move('In progress');
  const head = must('commits', await call('GET', `/api/v1/projects/${pid}/repository/commits?limit=1`), 200)[0].sha;
  await move('Fixed', async () => { await dialog.getByLabel('Fix commit').fill(head.slice(0, 12)); });
  await page.screenshot({ path: `${shots}/m13-02-fixed.png`, fullPage: true });
  await dialog.getByRole('button', { name: 'Close' }).click();
  step('fixed ' + head);

  // A real sandbox build of a commit that contains the fix moves it to RETEST.
  const build = must('build', await call('POST', `/api/v1/projects/${pid}/builds`, null, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  const defects = must('defects', await call('GET', `/api/v1/projects/${pid}/defects`), 200);
  let status = '';
  for (let i = 0; i < 120 && status !== 'RETEST'; i++) {
    await page.waitForTimeout(1000);
    status = must('defect', await call('GET', `/api/v1/defects/${defects[0].id}`), 200).defect.status;
  }
  const runs = must('runs', await call('GET', `/api/v1/projects/${pid}/runs`), 200);
  console.log('BUILD', build.runId ?? '', JSON.stringify(runs[0] && { kind: runs[0].kind, outcome: runs[0].outcome, exitCode: runs[0].exitCode,
    commitSha: runs[0].commitSha }));
  if (status !== 'RETEST') throw new Error('defect did not reach RETEST: ' + status);
  step('retest');

  // A passing re-execution, then closure.
  await page.goto(`${base}/projects/${pid}/testing`);
  await page.getByText('Cart total with two coffees').click();
  dialog = page.getByRole('dialog');
  await dialog.getByLabel('Actual result').fill('Total is 7.00');
  await dialog.getByRole('button', { name: 'Record result' }).click();
  await dialog.getByRole('table', { name: 'Executions' }).locator('tbody tr').nth(1).waitFor();
  await dialog.getByRole('button', { name: 'Close' }).click();
  await page.goto(`${base}/projects/${pid}/defects`);
  await page.getByText(/TC-0001 fails/).click();
  dialog = page.getByRole('dialog');
  await dialog.getByRole('table', { name: 'History' }).getByText('Platform').waitFor();
  await move('Closed', async () => {
    await dialog.getByRole('combobox', { name: 'Re-execution' }).click();
    await page.getByRole('option', { name: /TC-0001 pass/ }).click();
  });
  console.log('HISTORY', (await dialog.getByRole('table', { name: 'History' }).locator('tr').allTextContents()).join(' | '));
  await page.screenshot({ path: `${shots}/m13-03-closed.png`, fullPage: true });
  await dialog.getByRole('button', { name: 'Close' }).click();
  await page.getByRole('table', { name: 'Defects' }).getByText('Closed').waitFor();
  await page.screenshot({ path: `${shots}/m13-04-register.png`, fullPage: true });
  const csv = await page.evaluate(async (u) => (await fetch(u, { credentials: 'same-origin' })).text(),
    `/api/v1/projects/${pid}/defects/export?format=csv`);
  console.log('CSV', csv.split('\r\n').slice(0, 2).join(' / ').slice(0, 400));
  await browser.close();
  console.log('DONE');
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
