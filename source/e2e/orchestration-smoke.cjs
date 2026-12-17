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

  // Model, price and a model for every agent
  must('model', await call('POST', '/api/v1/admin/ai/models', { modelId: MODEL, displayName: 'Vendor Model 9' }), 200, 201);
  must('price', await call('POST', '/api/v1/admin/ai/prices', { modelId: MODEL, inputPerMtok: 3, outputPerMtok: 15, cacheWritePerMtok: 3.75,
    cacheReadPerMtok: 0.3 }), 200, 201);
  const agents = must('agents', await call('GET', '/api/v1/admin/ai/agents'), 200);
  for (const a of agents) {
    const versions = must('versions', await call('GET', `/api/v1/admin/ai/agents/${a.role}/versions`), 200);
    const v = versions[0];
    must('version ' + a.role, await call('POST', `/api/v1/admin/ai/agents/${a.role}/versions`, { systemPrompt: v.systemPrompt,
      allowedTools: v.allowedTools, modelId: MODEL, maxSteps: 30, maxOutputTokens: 4000, turnTimeoutSeconds: 120, notes: 'smoke', activate: true }), 201);
  }
  const me = must('me', await call('GET', '/api/v1/auth/me'), 200).user;
  for (const c of ['ARCHITECT', 'DEVELOPER']) {
    must('capability ' + c, await call('PUT', `/api/v1/admin/users/${me.id}/capabilities/${c}`, { reason: 'smoke' }), 200);
  }
  step('agents and capabilities');

  // Project, settings, opt-ins, requirements, questionnaire, baseline, repository
  const project = must('project', await call('POST', '/api/v1/projects', { name: 'Coffee shop', autonomyMode: 'APPROVAL_BASED',
    repositoryMode: 'LOCAL' }), 201);
  const pid = project.id;
  must('settings', await call('PUT', `/api/v1/projects/${pid}/settings`, { targetScope: ['ARCHITECTURE', 'DEVELOPMENT'],
    buildCommands: ['bash build.sh'], testCommands: [], cycleLimit: 3 }, { 'If-Match': `"${project.settings.version}"` }), 200);
  const disclosure = must('optins', await call('GET', `/api/v1/projects/${pid}/optins`), 200).currentDisclosure.version;
  for (const scope of ['REQ_DOCS', 'SOURCE_CODE']) {
    const req = must('optin ' + scope, await call('POST', `/api/v1/projects/${pid}/optins/${scope}/request`, { disclosureVersion: disclosure }), 200, 201);
    must('approve ' + scope, await call('POST', `/api/v1/admin/optin-requests/${req.optInId}/approve`, { disclosureVersion: disclosure }), 200);
  }
  must('document', await call('POST', `/api/v1/projects/${pid}/documents/text`, { title: 'Vision',
    markdown: '# Ordering\n\nCustomers order ahead in the app and pay by card.' }), 201);
  await script([toolTurn(['q1', 'submit_questionnaire', { coverage, questions: [] }]), finalTurn('Nothing to ask.')]);
  const analysis = must('analysis', await call('POST', `/api/v1/projects/${pid}/analysis`, { mode: 'EXTRACT' },
    { 'Idempotency-Key': crypto.randomUUID() }), 202);
  for (let i = 0; i < 60; i++) {
    const s = must('session', await call('GET', `/api/v1/agent-sessions/${analysis.sessionId}`), 200);
    if (!['QUEUED', 'RUNNING'].includes(s.status)) { console.log('ANALYST', s.status); break; }
    await page.waitForTimeout(500);
  }
  for (const t of ['Customers can order ahead in the app.', 'Customers can pay by card.']) {
    must('requirement', await call('POST', `/api/v1/projects/${pid}/requirements`, { type: 'FUNCTIONAL', text: t, priority: 'MUST',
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
  step('project ready');

  // Ask the Orchestrator for a plan from the Overview
  await script([
    toolTurn(['p1', 'propose_plan', { goal: 'Order ahead', summary: 'Design the ordering flow, then build it', tasks: [
      { key: 'A1', title: 'Design the ordering flow', description: 'System context and decisions', stage: 'ARCHITECTURE', requirementKeys: ['FR-001'] },
      { key: 'D1', title: 'Build ordering', description: 'Implement order ahead', stage: 'DEVELOPMENT', dependsOn: ['A1'], requirementKeys: ['FR-001', 'FR-002'] },
    ] }]),
    finalTurn('Plan proposed.'),
  ]);
  await page.goto(`${base}/projects/${pid}`);
  await page.getByText('No plan yet.').waitFor();
  await page.getByLabel('What should the plan achieve?').fill('Deliver order ahead with card payment');
  await page.getByRole('button', { name: 'Ask the Orchestrator for a plan' }).click();
  await page.getByText('Plan v1: Order ahead').waitFor({ timeout: 30000 });
  console.log('TASKS', (await page.getByRole('table', { name: 'Plan tasks' }).locator('tbody tr').allTextContents()).join(' | '));

  // Pre-flight, then start; the Architect runs
  await script([
    toolTurn(['a1', 'submit_architecture', { artifactType: 'SYSTEM_CONTEXT', title: 'Ordering context',
      content: 'Customers use the app; the shop receives orders; payments go to a card provider.',
      basis: [{ statement: 'Customers order ahead', classification: 'CONFIRMED_REQUIREMENT', requirementKeys: ['FR-001'] },
        { statement: 'A card provider with an API is available', classification: 'ASSUMPTION' }] }]),
    toolTurn(['a2', 'submit_diagram', { key: 'context', title: 'Context diagram', format: 'MERMAID',
      source: 'flowchart LR\n  Customer --> App --> Shop' }]),
    toolTurn(['a3', 'submit_adr', { title: 'Modular monolith', status: 'ACCEPTED', context: 'One small team',
      decision: 'One deployable application', alternatives: 'Microservices', consequences: 'Simple operations', requirementKeys: ['FR-001'] }]),
    finalTurn('Architecture delivered.'),
  ]);
  await page.getByRole('button', { name: 'Run the pre-flight check' }).click();
  await page.getByRole('list', { name: 'Pre-flight check' }).waitFor();
  console.log('PREFLIGHT', (await page.getByRole('list', { name: 'Pre-flight check' }).locator('li').allTextContents()).join(' | '));
  await page.screenshot({ path: `${shots}/m11-01-preflight.png`, fullPage: true });
  await page.getByRole('button', { name: 'Confirm and start' }).click();
  await page.getByText(/architecture checkpoint waits for a decision/).waitFor({ timeout: 45000 });
  console.log('STAGES', (await page.getByRole('list', { name: 'Stages' }).locator('li').allTextContents()).join(' | '));
  await page.screenshot({ path: `${shots}/m11-02-checkpoint.png`, fullPage: true });

  await page.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Architecture' }).click();
  await page.getByText('System context: Ordering context').waitFor();
  console.log('ARCHITECTURE', (await page.getByText(/artifact types · package/).textContent()).trim());
  await page.screenshot({ path: `${shots}/m11-03-architecture.png`, fullPage: true });

  async function decide(checkpoint, nextScript) {
    if (nextScript) await script(nextScript);
    await page.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Approvals' }).click();
    await page.reload(); // the list also refreshes itself every 10 s
    const row = page.getByRole('table', { name: 'Checkpoints' }).getByRole('row', { name: new RegExp('^' + checkpoint) });
    await row.getByRole('button', { name: 'Decide' }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Approve' }).click();
    await page.getByRole('dialog').waitFor({ state: 'detached' });
    console.log('DECIDED', checkpoint);
  }
  async function awaitCheckpoint(checkpoint) {
    for (let i = 0; i < 90; i++) {
      const e = must('execution', await call('GET', `/api/v1/projects/${pid}/execution`), 200);
      if (e.state && e.state.status === 'WAITING_APPROVAL' && e.state.pendingCheckpoint === checkpoint) return e;
      if (e.state && e.state.status === 'PAUSED') throw new Error('Paused: ' + e.state.pauseReason);
      await page.waitForTimeout(500);
    }
    throw new Error('No checkpoint ' + checkpoint);
  }

  await decide('Architecture', [
    toolTurn(['d1', 'submit_implementation_plan', { summary: 'Order form first, then payment', items: [
      { key: 'I1', title: 'Order form', requirementKeys: ['FR-001'] }, { key: 'I2', title: 'Card payment', requirementKeys: ['FR-002'] }] }]),
    finalTurn('Implementation plan submitted.'),
  ]);
  await awaitCheckpoint('DEVELOPMENT_PLAN');
  await decide('Development plan', [
    toolTurn(['w1', 'write_file', { path: 'src/order.txt', content: 'order ahead\n' }]),
    toolTurn(['w2', 'commit_changes', { message: 'Add order ahead', branch: 'aisep/order-ahead' }]),
    finalTurn('Order ahead implemented.'),
  ]);
  await awaitCheckpoint('DEVELOPMENT_COMPLETION');
  await decide('Development completion');

  await page.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Overview' }).click();
  await page.getByText('Delivery summary').waitFor({ timeout: 45000 });
  console.log('SUMMARY', (await page.getByLabel('Delivery summary').textContent()).trim());
  console.log('PROJECT STATE', must('project', await call('GET', `/api/v1/projects/${pid}`), 200).state);
  await page.screenshot({ path: `${shots}/m11-04-delivered.png`, fullPage: true });
  await browser.close();
  console.log('DONE');
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
