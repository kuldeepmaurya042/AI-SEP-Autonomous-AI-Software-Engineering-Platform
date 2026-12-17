// Browser smoke test of M16 release management against a running AI-SEP (Anthropic simulated by WireMock).
// A full-scope autonomous project is run by the orchestration engine (simulated agents), then built, tested,
// scanned and documented through the API. In the UI: the Release section shows every criterion with its
// evidence, the Owner records a traceability deviation, the deployment is verified from the generated guide,
// the candidate is prepared and packaged automatically, the Owner gives the final release approval under
// Approvals, and the Release section shows RELEASED with the package, whose checksum is verified.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_WIREMOCK=http://127.0.0.1:8099]
//        [AISEP_SHOTS=dir] AISEP_ZIP=<zip with build.sh and run-tests.sh> node release-smoke.cjs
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
  const until = async (label, fn, tries = 180, ms = 1000) => {
    for (let i = 0; i < tries; i++) { const v = await fn(); if (v) return v; await page.waitForTimeout(ms); }
    throw new Error('Timed out: ' + label);
  };

  for (const [name, ref, purpose] of [['shell', 'aisep/base:noble', 'BUILD'], ['trivy', 'aisep/trivy:1', 'TOOL'],
    ['render', 'aisep/render:1', 'TOOL']]) {
    must('image ' + name, await call('POST', '/api/v1/admin/sandbox-images', { name, reference: ref, purpose, description: name }), 201);
  }
  must('model', await call('POST', '/api/v1/admin/ai/models', { modelId: MODEL, displayName: 'Vendor Model 9' }), 200, 201);
  must('price', await call('POST', '/api/v1/admin/ai/prices', { modelId: MODEL, inputPerMtok: 3, outputPerMtok: 15, cacheWritePerMtok: 3.75,
    cacheReadPerMtok: 0.3 }), 200, 201);
  for (const a of must('agents', await call('GET', '/api/v1/admin/ai/agents'), 200)) {
    const v = must('versions', await call('GET', `/api/v1/admin/ai/agents/${a.role}/versions`), 200)[0];
    must('version ' + a.role, await call('POST', `/api/v1/admin/ai/agents/${a.role}/versions`, { systemPrompt: v.systemPrompt,
      allowedTools: v.allowedTools, modelId: MODEL, maxSteps: 30, maxOutputTokens: 4000, turnTimeoutSeconds: 120, notes: 'smoke', activate: true }), 201);
  }
  const me = must('me', await call('GET', '/api/v1/auth/me'), 200).user;
  for (const c of ['ARCHITECT', 'DEVELOPER', 'TESTER', 'SECURITY_TESTER', 'DOCUMENTATION']) {
    must('capability ' + c, await call('PUT', `/api/v1/admin/users/${me.id}/capabilities/${c}`, { reason: 'smoke' }), 200);
  }
  const stagesAll = ['ARCHITECTURE', 'DEVELOPMENT', 'TESTING', 'SECURITY_REVIEW', 'DOCUMENTATION'];
  const project = must('project', await call('POST', '/api/v1/projects', { name: 'Coffee release', autonomyMode: 'AUTONOMOUS',
    repositoryMode: 'LOCAL' }), 201);
  const pid = project.id;
  must('settings', await call('PUT', `/api/v1/projects/${pid}/settings`, { targetScope: stagesAll, buildCommands: ['bash build.sh'],
    testCommands: ['bash run-tests.sh'], cycleLimit: 3 }, { 'If-Match': `"${project.settings.version}"` }), 200);
  const disclosure = must('optins', await call('GET', `/api/v1/projects/${pid}/optins`), 200).currentDisclosure.version;
  for (const scope of ['REQ_DOCS', 'SOURCE_CODE']) {
    const req = must('optin ' + scope, await call('POST', `/api/v1/projects/${pid}/optins/${scope}/request`, { disclosureVersion: disclosure }), 200, 201);
    must('approve ' + scope, await call('POST', `/api/v1/admin/optin-requests/${req.optInId}/approve`, { disclosureVersion: disclosure }), 200);
  }
  must('document', await call('POST', `/api/v1/projects/${pid}/documents/text`, { title: 'Vision', markdown: '# Coffee\n\nSearch the menu, order.' }), 201);
  await script([toolTurn(['q1', 'submit_questionnaire', { coverage, questions: [] }]), finalTurn('Nothing to ask.')]);
  const analysis = must('analysis', await call('POST', `/api/v1/projects/${pid}/analysis`, { mode: 'EXTRACT' }, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  await until('analysis', async () => !['QUEUED', 'RUNNING'].includes(must('s', await call('GET', `/api/v1/agent-sessions/${analysis.sessionId}`), 200).status), 60, 500);
  for (const t of ['Customers can search the menu by name.', 'Customers can order a coffee.']) {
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
  if (imported !== 201) throw new Error('import ' + imported);
  step('project ready');

  // The orchestrated run over all five stages.
  const tasks = stagesAll.map((s, i) => ({ key: 'K' + (i + 1), title: 'Work for ' + s, description: 'Do the work', stage: s,
    dependsOn: i ? ['K' + i] : [], requirementKeys: ['FR-001'] }));
  await script([toolTurn(['p1', 'propose_plan', { goal: 'Coffee shop', tasks }]), finalTurn('Plan proposed.')]);
  const planned = must('plan', await call('POST', `/api/v1/projects/${pid}/plans`, { goal: 'Build the shop' }, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  await until('plan', async () => !['QUEUED', 'RUNNING'].includes(must('s', await call('GET', `/api/v1/agent-sessions/${planned.sessionId}`), 200).status), 60, 500);
  const artifactTypes = ['SYSTEM_CONTEXT', 'ARCHITECTURE_OVERVIEW', 'COMPONENT_DESIGN', 'MODULE_STRUCTURE', 'DATA_MODEL', 'DATABASE_DESIGN',
    'API_DESIGN', 'SEQUENCE_FLOWS', 'DEPLOYMENT_ARCHITECTURE', 'SECURITY_ARCHITECTURE', 'INTEGRATION_DESIGN', 'NON_FUNCTIONAL_DESIGN',
    'TECHNOLOGY_STACK', 'OPERATIONS_DESIGN'];
  const turns = artifactTypes.map((t, i) => toolTurn(['a' + i, 'submit_architecture', { artifactType: t, title: t.replaceAll('_', ' '),
    content: `The coffee shop ${t.toLowerCase().replaceAll('_', ' ')}: one Python service.`,
    basis: [{ statement: 'Customers order coffee', classification: 'CONFIRMED_REQUIREMENT', requirementKeys: ['FR-001'] }] }]));
  turns.push(toolTurn(['adr', 'submit_adr', { title: 'Use one Python service', status: 'ACCEPTED', context: 'Small shop', decision: 'One deployable',
    alternatives: 'Microservices', consequences: 'Simple operations', requirementKeys: ['FR-001', 'FR-002'] }]), finalTurn('Architecture delivered.'),
  toolTurn(['d1', 'submit_implementation_plan', { summary: 'One step', items: [{ key: 'I1', title: 'Menu search', requirementKeys: ['FR-001'] }] }]),
  finalTurn('Planned.'),
  toolTurn(['w1', 'write_file', { path: 'app.py', content: "print('coffee')\n" }]),
  toolTurn(['w2', 'commit_changes', { message: 'Add the shop', branch: 'aisep/shop' }]), finalTurn('Implemented.'),
  finalTurn('Testing designed.'),
  toolTurn(['s1', 'submit_threat_model', { components: [{ name: 'Menu API', threats: [{ category: 'TAMPERING', threat: 'Orders altered in transit',
    mitigation: 'TLS only', status: 'MITIGATED', requirementKeys: ['FR-002'] }] }] }]), finalTurn('Security reviewed.'),
  finalTurn('Documentation planned.'));
  await script(turns);
  must('confirm', await call('POST', `/api/v1/projects/${pid}/preflight/confirm`, {}), 200);
  await until('execution', async () => {
    const e = must('execution', await call('GET', `/api/v1/projects/${pid}/execution`), 200);
    if (e.state && e.state.status === 'PAUSED') throw new Error('Paused: ' + e.state.pauseReason);
    return e.state && e.state.status === 'COMPLETED';
  }, 120, 1000);
  step('execution completed');

  // The Release section before the evidence.
  await page.goto(`${base}/projects/${pid}/release`);
  const criteria = page.getByRole('table', { name: 'Release criteria' });
  await criteria.getByText('REL-15').waitFor();
  console.log('READINESS', (await page.getByText(/criteria met|Ready for release/).first().textContent()).trim());
  await page.screenshot({ path: `${shots}/m16-01-readiness-before.png`, fullPage: true });

  // Build, an automated test case run by the project's commands, a scope and a secret scan, through the API.
  const build = must('build', await call('POST', `/api/v1/projects/${pid}/builds`, {}, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  await until('build', async () => must('run', await call('GET', `/api/v1/runs/${build.runId}`), 200).outcome);
  must('case', await call('POST', `/api/v1/projects/${pid}/test-cases`, { title: 'Search the menu', requirementKeys: ['FR-001'], category: 'POSITIVE',
    objective: 'Search', steps: ['Run the automated test'], expected: 'Found', executionMode: 'AUTOMATED', tags: ['unit'] }), 201);
  must('plan', await call('POST', `/api/v1/projects/${pid}/test-plans`, { title: 'Release 1', objective: 'Cover the baseline' }), 200, 201);
  must('suite', await call('POST', `/api/v1/projects/${pid}/test-suites`, { name: 'Project tests', tags: ['unit'], runner: 'PROJECT_COMMANDS' }), 200, 201);
  const tr = must('test run', await call('POST', `/api/v1/projects/${pid}/test-suites/TS-01/runs`, {}, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  await until('test run', async () => must('r', await call('GET', `/api/v1/projects/${pid}/test-suite-runs/${tr.testRunId}`), 200).run.status === 'INGESTED');
  const now = Date.now();
  const scope = must('scope', await call('POST', `/api/v1/projects/${pid}/security/scopes`, { targets: [{ type: 'SOURCE', ref: '' }],
    tools: ['TRIVY_SECRET'], windowStart: new Date(now - 3600e3).toISOString(), windowEnd: new Date(now + 86400e3).toISOString(),
    authorizationStatement: 'The Owner authorizes scanning the source.' }), 200, 201);
  must('confirm scope', await call('POST', `/api/v1/security/scopes/${scope.id}/confirm`, {}), 200);
  must('scan', await call('POST', `/api/v1/projects/${pid}/security/scans`, { tool: 'TRIVY_SECRET' }, { 'Idempotency-Key': crypto.randomUUID() }), 202);
  await until('scan', async () => must('scans', await call('GET', `/api/v1/projects/${pid}/security/scans`), 200).some((s) => s.status === 'INGESTED'));
  const readiness = must('readiness', await call('GET', `/api/v1/projects/${pid}/release-readiness`), 200);
  for (const t of readiness.requiredDocuments) {
    must('generate ' + t, await call('POST', `/api/v1/projects/${pid}/generated-documents`, { type: t }), 202);
  }
  await until('documents', async () => {
    const docs = must('documents', await call('GET', `/api/v1/projects/${pid}/generated-documents`), 200);
    return docs.length >= readiness.requiredDocuments.length && !docs.some((d) => d.status === 'RENDERING');
  }, 450, 2000);
  step('evidence recorded');

  // In the UI: the deviation for FR-002, then the deployment verification.
  await page.reload();
  await criteria.getByText(/FR-002/).first().waitFor();
  await page.getByLabel('Requirement').fill('FR-002');
  await page.getByLabel('Reason').fill('Ordering is verified by hand at the counter.');
  await page.getByRole('button', { name: 'Record deviation' }).click();
  await page.getByText('Deviation recorded.').waitFor();
  await page.getByRole('button', { name: 'Verify deployment' }).click();
  await page.getByText('Deployment verification started in the sandbox.').waitFor();
  const verifications = await until('verification', async () => {
    const v = must('verifications', await call('GET', `/api/v1/projects/${pid}/deployment-verifications`), 200);
    if (!v.length) return null;
    const run = must('run', await call('GET', `/api/v1/runs/${v[0].runId}`), 200);
    return run.outcome ? { v, run } : null;
  });
  console.log('DEPLOY RUN', verifications.run.kind, verifications.run.outcome, 'exit', verifications.run.exitCode);
  await page.screenshot({ path: `${shots}/m16-02-deviation-verification.png`, fullPage: true });

  // The candidate is prepared and packaged automatically; the project becomes ready for release.
  await until('ready', async () => {
    must('readiness', await call('GET', `/api/v1/projects/${pid}/release-readiness`), 200);
    return must('project', await call('GET', `/api/v1/projects/${pid}`), 200).state === 'READY_FOR_RELEASE';
  });
  await page.reload();
  await page.getByText('Ready for release').first().waitFor();
  await page.getByText(/awaits the Owner's final release approval/).waitFor();
  console.log('CRITERIA', (await criteria.locator('tbody tr').allTextContents()).map((t) => t.slice(0, 60)).join(' | '));
  await page.screenshot({ path: `${shots}/m16-03-ready-for-release.png`, fullPage: true });

  // The Owner's final release approval under Approvals.
  await page.getByRole('link', { name: 'Open Approvals' }).click();
  await page.reload();
  const row = page.getByRole('table', { name: 'Checkpoints' }).getByRole('row', { name: /^Final release/ });
  await row.getByRole('button', { name: 'Decide' }).click();
  await page.screenshot({ path: `${shots}/m16-04-final-approval.png`, fullPage: true });
  await page.getByRole('dialog').getByRole('button', { name: 'Approve' }).click();
  await page.getByRole('dialog').waitFor({ state: 'detached' });
  await until('released', async () => must('project', await call('GET', `/api/v1/projects/${pid}`), 200).state === 'RELEASED', 60);
  await page.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Release' }).click();
  const releases = page.getByRole('table', { name: 'Releases' });
  await releases.getByText('RELEASED', { exact: true }).waitFor();
  const list = must('releases', await call('GET', `/api/v1/projects/${pid}/releases`), 200);
  const rel = list.find((r) => r.status === 'RELEASED');
  const digest = await page.evaluate(async (u) => {
    const r = await fetch(u, { credentials: 'same-origin' });
    const b = await r.arrayBuffer();
    const h = await crypto.subtle.digest('SHA-256', b);
    return { header: r.headers.get('X-Checksum-SHA256'), actual: [...new Uint8Array(h)].map((x) => x.toString(16).padStart(2, '0')).join(''), size: b.byteLength };
  }, `/api/v1/releases/${rel.id}/package`);
  if (digest.actual !== rel.packageSha256 || digest.header !== rel.packageSha256) throw new Error('package checksum mismatch');
  console.log('RELEASED', rel.key, rel.commitSha.slice(0, 12), 'package', digest.size, 'bytes sha256', digest.actual.slice(0, 16));
  await page.screenshot({ path: `${shots}/m16-05-released.png`, fullPage: true });
  await browser.close();
  console.log('DONE');
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
