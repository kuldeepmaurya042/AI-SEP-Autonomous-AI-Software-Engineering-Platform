// Browser smoke test of M9 requirements and clarification against a running AI-SEP whose provider
// endpoint is a local WireMock simulator of the Anthropic API (no real key is available):
// first admin (setup + MFA) -> model, price and Analyst definition -> project with a typed document
// and an approved opt-in -> the Analyst run is started from the Requirements section; the simulator
// plays the model's tool calls (read the document, submit requirements with sources, an incomplete
// questionnaire that is refused, then a complete one with registers) -> requirements with sources,
// questionnaire answering, a baseline draft approved at the checkpoint, exports and a change request.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_WIREMOCK=http://127.0.0.1:8099]
//        [AISEP_SHOTS=dir] node requirements-smoke.cjs
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const base = process.env.AISEP_URL || 'http://localhost:8080';
const wiremock = process.env.AISEP_WIREMOCK || 'http://127.0.0.1:8099';
const shots = process.env.AISEP_SHOTS || '.';
const token = fs.readFileSync(process.env.AISEP_BOOTSTRAP_TOKEN_FILE, 'utf8').trim();
const adminPw = 'Smoke-' + crypto.randomBytes(9).toString('hex');
const MODEL = 'vendor-model-9';

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

// Messages API event streams in the documented format.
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
  const scenario = 'req-' + crypto.randomUUID();
  for (let i = 0; i < streams.length; i++) {
    const r = await fetch(`${wiremock}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
      scenarioName: scenario, requiredScenarioState: i === 0 ? 'Started' : `step${i}`, newScenarioState: `step${i + 1}`,
      request: { method: 'POST', url: '/v1/messages' },
      response: { status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: streams[i] } }) });
    if (r.status !== 201) throw new Error('WireMock mapping ' + r.status);
  }
  // The model lookup used when the administrator approves the model.
  await fetch(`${wiremock}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
    request: { method: 'GET', urlPattern: '/v1/models/.*' },
    response: { status: 200, headers: { 'Content-Type': 'application/json' },
      jsonBody: { type: 'model', id: MODEL, display_name: 'Vendor Model 9', created_at: '2026-07-24T00:00:00Z',
        max_input_tokens: 300000, max_tokens: 32000 } } }) });
}

const coverage = (complete) => [
  ...['MISSING', 'AMBIGUOUS', 'CONTRADICTORY', 'TECHNOLOGY', 'INFRASTRUCTURE', 'DATABASE', 'SECURITY', 'INTEGRATION', 'PERFORMANCE',
    'ACCEPTANCE_CRITERIA', 'OPERATIONAL', ...(complete ? ['BACKUP_RECOVERY'] : [])].map((item) => ({ item, status: 'COVERED', note: '' })),
  ...['ARCHITECTURE', 'TESTABILITY', 'SECURITY', 'OPERATIONS'].map((item) => ({ item, status: 'COVERED', note: '' })),
];

(async () => {
  const browser = await chromium.launch();
  const admin = await (await browser.newContext({ acceptDownloads: true })).newPage();
  const step = (m) => console.log('STEP', m, '->', admin.url());

  await script([]);
  await admin.goto(base + '/setup');
  await admin.getByLabel('Setup token').fill(token);
  await admin.getByLabel('Username').fill('admin');
  await admin.getByLabel('E-mail').fill('admin@example.test');
  await admin.getByLabel('Display name').fill('Smoke Admin');
  await admin.getByLabel('Password').fill(adminPw);
  await admin.getByRole('button', { name: 'Create administrator' }).click();
  await admin.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  await admin.getByLabel('Username or e-mail').fill('admin');
  await admin.getByLabel('Password').fill(adminPw);
  await admin.getByRole('button', { name: 'Sign in' }).click();
  await admin.getByText('Or enter this key manually').waitFor();
  await admin.getByLabel('6-digit code').fill(totp((await admin.locator('code').textContent()).trim()));
  await admin.getByRole('button', { name: 'Turn on' }).click();
  await admin.getByRole('button', { name: 'I have saved them' }).click();
  step('signed in');

  const call = (method, url, body) => admin.evaluate(async ([m, u, b]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf) }, body: b ? JSON.stringify(b) : undefined });
    return { status: r.status, body: await r.json().catch(() => null) };
  }, [method, url, body]);

  // Model, price and the Analyst's definition through the AI page
  await admin.getByRole('link', { name: 'AI', exact: true }).click();
  await admin.getByLabel('Model identifier').fill(MODEL);
  await admin.getByRole('button', { name: 'Approve', exact: true }).click();
  await admin.getByRole('cell', { name: MODEL, exact: true }).waitFor();
  const price = await call('POST', '/api/v1/admin/ai/prices', { modelId: MODEL, inputPerMtok: 3, outputPerMtok: 15, cacheWritePerMtok: 3.75, cacheReadPerMtok: 0.3 });
  console.log('PRICE', price.status);
  await admin.getByRole('tab', { name: 'Agents' }).click();
  await admin.getByRole('button', { name: 'Versions of Requirements Analyst' }).click();
  const defDialog = admin.getByRole('dialog');
  await defDialog.getByRole('button', { name: 'New version' }).click();
  await defDialog.getByLabel('Model').click();
  await admin.getByRole('option', { name: MODEL }).click();
  await defDialog.getByLabel('Max output tokens').fill('4000');
  await defDialog.getByRole('button', { name: 'Save version' }).click();
  await defDialog.getByText('v2 (active)').waitFor();
  await defDialog.getByRole('button', { name: 'Close' }).click();

  // Project, typed requirement document, approved opt-in
  await admin.getByRole('link', { name: 'Projects' }).click();
  await admin.getByRole('button', { name: 'New project' }).click();
  await admin.getByRole('dialog').getByLabel('Name').fill('Coffee shop');
  await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
  await admin.getByRole('heading', { name: /Coffee shop/ }).waitFor();
  const projectId = admin.url().split('/projects/')[1].split('/')[0];
  const doc = await call('POST', `/api/v1/projects/${projectId}/documents/text`, { title: 'Vision',
    markdown: '# Ordering\n\nCustomers order ahead in the app and pay by card.\n\n# Loyalty\n\nEvery tenth coffee is free.' });
  console.log('DOCUMENT', doc.status, doc.body.versionNo);
  const disclosure = (await call('GET', `/api/v1/projects/${projectId}/optins`)).body.currentDisclosure.version;
  const req = await call('POST', `/api/v1/projects/${projectId}/optins/REQ_DOCS/request`, { disclosureVersion: disclosure });
  const approved = await call('POST', `/api/v1/admin/optin-requests/${req.body.optInId}/approve`, { disclosureVersion: disclosure });
  console.log('OPT-IN', req.status, approved.status);

  const src = (location) => ({ documentId: doc.body.documentId, version: 1, location });
  await script([
    toolTurn(['t1', 'read_requirements', { part: 'documents' }]),
    toolTurn(['t2', 'submit_extracted_requirements', { requirements: [
      { type: 'FUNCTIONAL', text: 'Customers can order ahead in the app.', priority: 'MUST', acceptanceCriteria: 'An order placed in the app is queued at the shop', sourceRefs: [src('Ordering')] },
      { type: 'FUNCTIONAL', text: 'Customers can pay by card.', priority: 'MUST', sourceRefs: [src('Ordering')] },
      { type: 'FUNCTIONAL', text: 'Every tenth coffee is free.', priority: 'SHOULD', sourceRefs: [src('Loyalty')] }] }]),
    toolTurn(['t3', 'submit_questionnaire', { coverage: coverage(false), questions: [] }]),
    toolTurn(['t4', 'submit_questionnaire', { coverage: coverage(true), questions: [
      { relatedRequirementKeys: ['FR-002'], category: 'INTEGRATION', text: 'Which card payment provider should be used?',
        reason: 'The payment integration depends on it', impact: 'Payment cannot be designed', priority: 'MANDATORY', suggestedAnswers: ['Stripe', 'Adyen'] },
      { relatedRequirementKeys: ['FR-003'], category: 'AMBIGUOUS', lens: 'TESTABILITY', text: 'Does the loyalty count reset each year?',
        reason: 'The vision does not say', impact: 'Loyalty rules may be wrong', priority: 'OPTIONAL' }] }],
    ['t5', 'submit_registers', { entries: [{ register: 'RISK', text: 'Card provider outage stops app orders' },
      { register: 'CONSTRAINT', text: 'Must run in the existing shop network' }] }]),
    finalTurn('I extracted **3 requirements** and asked 2 questions.'),
  ]);

  // Run the analysis from the Requirements section
  await admin.reload();
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Requirements' }).click();
  await admin.getByText('No requirements yet.', { exact: false }).waitFor();
  await admin.getByRole('button', { name: 'Run requirements analysis' }).click();
  await admin.getByRole('dialog').getByLabel('Additional instructions (optional)').fill('Focus on the ordering flow.');
  await admin.screenshot({ path: `${shots}/m9-01-run.png`, fullPage: true });
  await admin.getByRole('dialog').getByRole('button', { name: 'Start' }).click();
  await admin.getByText('The Requirements Analyst started', { exact: false }).waitFor();
  let sessions;
  for (let i = 0; i < 40; i++) {
    sessions = (await call('GET', `/api/v1/projects/${projectId}/agent-sessions`)).body;
    if (sessions.length && !['QUEUED', 'RUNNING'].includes(sessions[0].status)) break;
    await admin.waitForTimeout(500);
  }
  console.log('SESSION', sessions[0].status, sessions[0].stepCount);
  const calls = (await call('GET', `/api/v1/agent-sessions/${sessions[0].id}/tool-calls`)).body;
  console.log('TOOL CALLS', JSON.stringify(calls.map((c) => [c.toolKey, c.decision, c.error, (c.result || '').slice(0, 90)])));
  await admin.reload();
  await admin.getByRole('cell', { name: /Customers can order ahead/ }).waitFor();
  console.log('REQUIREMENTS', (await admin.getByRole('table', { name: 'Requirements' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m9-02-requirements.png`, fullPage: true });
  const project = (await call('GET', `/api/v1/projects/${projectId}`)).body;
  console.log('STATE', project.state);

  // Edit a requirement: version 2, history kept
  await admin.getByRole('row', { name: /Every tenth coffee/ }).getByRole('button', { name: 'Edit' }).click();
  const edit = admin.getByRole('dialog');
  await edit.getByLabel('Requirement').fill('Every tenth coffee bought in the app is free.');
  await edit.getByLabel('Reason for the change').fill('Only app purchases count');
  await edit.getByRole('button', { name: 'Save' }).click();
  await admin.getByRole('cell', { name: /bought in the app/ }).waitFor();
  await admin.getByRole('row', { name: /bought in the app/ }).getByRole('button', { name: 'History' }).click();
  await admin.getByRole('dialog').getByRole('cell', { name: 'v2' }).waitFor();
  console.log('HISTORY', (await admin.getByRole('dialog').getByRole('table', { name: 'Versions' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m9-03-history.png`, fullPage: true });
  await admin.getByRole('dialog').getByRole('button', { name: 'Close' }).click();

  // Baseline blocked while a mandatory question is open
  await admin.getByRole('tab', { name: 'Baselines and changes' }).click();
  await admin.getByLabel('Summary').fill('Release 1 scope');
  await admin.getByRole('button', { name: 'Create draft' }).click();
  console.log('BLOCKED', (await admin.getByRole('alert').filter({ hasText: 'mandatory' }).textContent()).trim());

  // Clarifications: answer the mandatory question, record the optional one as an assumption
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Clarifications' }).click();
  await admin.getByText('Which card payment provider should be used?').waitFor();
  console.log('OPEN', (await admin.getByText(/mandatory question\(s\) open/).textContent()).trim());
  await admin.screenshot({ path: `${shots}/m9-04-questionnaire.png`, fullPage: true });
  const q1 = admin.getByRole('region', { name: 'Q-001' });
  await q1.getByLabel('Stripe').check();
  await q1.getByLabel('Your answer').fill('Stripe, through the shop account');
  await q1.getByRole('button', { name: 'Submit answer' }).click();
  await admin.getByText('All mandatory questions are answered').waitFor();
  const q2 = admin.getByRole('region', { name: 'Q-002' });
  await q2.getByLabel("I don't know yet; record this as an assumption").check();
  await q2.getByLabel('Your answer').fill('Assume the count never resets');
  await q2.getByRole('button', { name: 'Submit answer' }).click();
  await admin.getByText('Every question is answered.').waitFor();
  await admin.getByRole('tab', { name: /Assumptions/ }).click();
  await admin.getByRole('table', { name: 'Assumptions' }).waitFor();
  for (const t of ['Assumptions', 'Constraints', 'Risks']) {
    console.log('REGISTER', t, (await admin.getByRole('table', { name: t }).locator('tbody tr').allTextContents()).join(' | '));
  }
  await admin.screenshot({ path: `${shots}/m9-05-registers.png`, fullPage: true });

  // Baseline draft -> approval at the checkpoint -> exports
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Requirements' }).click();
  await admin.getByRole('tab', { name: 'Baselines and changes' }).click();
  await admin.getByLabel('Summary').fill('Release 1 scope');
  await admin.getByRole('button', { name: 'Create draft' }).click();
  await admin.getByText('Waiting for approval').waitFor();
  console.log('STATE', (await call('GET', `/api/v1/projects/${projectId}`)).body.state);
  await admin.getByRole('link', { name: 'Approvals' }).first().click();
  await admin.getByRole('button', { name: 'Decide' }).click();
  await admin.screenshot({ path: `${shots}/m9-06-approval.png`, fullPage: true });
  await admin.getByRole('dialog').getByRole('button', { name: 'Approve' }).click();
  await admin.getByRole('dialog').waitFor({ state: 'detached' });
  let state;
  for (let i = 0; i < 20; i++) {
    state = (await call('GET', `/api/v1/projects/${projectId}`)).body.state;
    if (state === 'BASELINED') break;
    await admin.waitForTimeout(500);
  }
  console.log('STATE', state);
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Requirements' }).click();
  await admin.getByRole('tab', { name: 'Baselines and changes' }).click();
  await admin.getByText('Approved', { exact: true }).waitFor();
  await admin.getByRole('button', { name: 'Open' }).click();
  const [download] = await Promise.all([admin.waitForEvent('download'), admin.getByRole('link', { name: 'Excel' }).click()]);
  const xlsx = await download.path();
  console.log('EXPORT', download.suggestedFilename(), fs.statSync(xlsx).size, 'bytes, zip magic', fs.readFileSync(xlsx).subarray(0, 2).toString());
  const md = await admin.evaluate(async (u) => (await fetch(u)).text(), (await admin.getByRole('link', { name: 'Markdown' }).getAttribute('href')));
  console.log('MARKDOWN', md.split('\n').filter((l) => l.startsWith('|') || l.startsWith('#')).slice(0, 8).join(' / '));
  await admin.screenshot({ path: `${shots}/m9-07-baseline.png`, fullPage: true });
  await admin.getByRole('dialog').getByRole('button', { name: 'Close' }).click();

  // Change request -> approval -> baseline 2
  await admin.getByRole('button', { name: 'New change request' }).click();
  const cr = admin.getByRole('dialog');
  await cr.getByLabel('Title').fill('Gift cards');
  await cr.getByLabel('Change', { exact: true }).click();
  await admin.getByRole('option', { name: 'Add' }).click();
  await cr.getByLabel('Requirement', { exact: true }).fill('Customers can pay with a gift card.');
  await admin.screenshot({ path: `${shots}/m9-08-change-request.png`, fullPage: true });
  await cr.getByRole('button', { name: 'Submit for approval' }).click();
  await admin.waitForTimeout(1000);
  await admin.screenshot({ path: `${shots}/m9-08b-change-request-submitted.png`, fullPage: true });
  await admin.getByRole('cell', { name: 'Gift cards' }).waitFor();
  const crApproval = (await call('GET', `/api/v1/projects/${projectId}/approvals`)).body.checkpoints
    .find((c) => c.latest?.decision === 'PENDING');
  console.log('CR CHECKPOINT', crApproval?.checkpoint);
  const decided = await call('POST', `/api/v1/approvals/${crApproval.latest.id}/decision`, { decision: 'APPROVED', comment: 'ok' });
  console.log('CR DECISION', decided.status);
  for (let i = 0; i < 20; i++) {
    const b = (await call('GET', `/api/v1/projects/${projectId}/baselines`)).body;
    if (b.some((x) => x.baselineNo === 2 && x.status === 'APPROVED')) break;
    await admin.waitForTimeout(500);
  }
  await admin.reload();
  await admin.getByRole('tab', { name: 'Baselines and changes' }).click();
  await admin.getByRole('cell', { name: 'Baseline 2' }).waitFor();
  console.log('BASELINES', (await admin.getByRole('table', { name: 'Baselines' }).locator('tbody tr').allTextContents()).join(' | '));
  console.log('CHANGE REQUESTS', (await admin.getByRole('table', { name: 'Change requests' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m9-09-baselines.png`, fullPage: true });
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
