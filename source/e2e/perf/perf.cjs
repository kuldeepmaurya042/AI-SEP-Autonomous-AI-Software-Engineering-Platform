// Phase 6 S4 performance and capacity runs against an installed AI-SEP (e2e/drill/run-drill.sh with
// DRILL_MODE=perf). The AI provider is a WireMock simulator of the Anthropic Messages API on the
// application host (loopback base URL), because no real key is available (ASM-02).
//   setup   first administrator (API, MFA), simulator model and agents, 100 users with their own
//           passwords, 50 projects with members, documents and opt-ins, 4 baselined projects with a
//           build command, the base sandbox image; writes STATE.
//   measure NFR-PERF-02 (dashboard first load at 20 Mbps, then navigation), NFR-PERF-03 (SSE event
//           delay), NFR-PERF-04 (job claimed after a slot frees), NFR-PERF-05 (50 MB upload accepted).
//   drive   NFR-CAP-01: keeps 10 agent sessions and 4 builds running for DURATION seconds while k6
//           runs the API load, then reports every failed job and session with its cause.
// Usage: NODE_TLS_REJECT_UNAUTHORIZED=0 AISEP_URL=https://172.30.0.10:8443 SIM=http://172.30.0.10:8099
//        STATE=state.json [AISEP_BOOTSTRAP_TOKEN=...] [DURATION=3600] node perf.cjs setup|measure|drive
const fs = require('fs');
const crypto = require('crypto');
const { Client, totp } = require('./client.cjs');
const base = process.env.AISEP_URL;
const sim = process.env.SIM;
const statePath = process.env.STATE;
const MODEL = 'sim-model-1';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const pct = (xs, p) => { const s = [...xs].sort((a, b) => a - b); return s[Math.min(s.length - 1, Math.ceil((p / 100) * s.length) - 1)]; };
const log = (...a) => console.log(new Date().toISOString(), ...a);

// ---------------------------------------------------------------- simulator
const ev = (type, data) => `event: ${type}\ndata: ${JSON.stringify(data)}\n\n`;
const start = () => ev('message_start', { type: 'message_start', message: { id: 'msg_' + crypto.randomUUID(), type: 'message', role: 'assistant',
  model: MODEL, content: [], stop_reason: null, usage: { input_tokens: 120, output_tokens: 1 } } });
const text = (i, t) => ev('content_block_start', { type: 'content_block_start', index: i, content_block: { type: 'text', text: '' } })
  + ev('content_block_delta', { type: 'content_block_delta', index: i, delta: { type: 'text_delta', text: t } })
  + ev('content_block_stop', { type: 'content_block_stop', index: i });
const tool = (i, id, name, input) => ev('content_block_start', { type: 'content_block_start', index: i, content_block: { type: 'tool_use', id, name, input: {} } })
  + ev('content_block_delta', { type: 'content_block_delta', index: i, delta: { type: 'input_json_delta', partial_json: JSON.stringify(input) } })
  + ev('content_block_stop', { type: 'content_block_stop', index: i });
const end = (reason) => ev('message_delta', { type: 'message_delta', delta: { stop_reason: reason }, usage: { output_tokens: 40 } })
  + ev('message_stop', { type: 'message_stop' });
const coverage = [
  ...['MISSING', 'AMBIGUOUS', 'CONTRADICTORY', 'TECHNOLOGY', 'INFRASTRUCTURE', 'DATABASE', 'SECURITY', 'INTEGRATION', 'PERFORMANCE',
    'ACCEPTANCE_CRITERIA', 'OPERATIONAL', 'BACKUP_RECOVERY'].map((item) => ({ item, status: 'COVERED', note: '' })),
  ...['ARCHITECTURE', 'TESTABILITY', 'SECURITY', 'OPERATIONS'].map((item) => ({ item, status: 'COVERED', note: '' })),
];
async function simulate(delayMs) {
  const post = (m) => fetch(`${sim}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(m) });
  await fetch(`${sim}/__admin/mappings/reset`, { method: 'POST' });
  const sse = (body) => ({ status: 200, headers: { 'Content-Type': 'text/event-stream' }, body, fixedDelayMilliseconds: delayMs });
  // A conversation that already holds a tool result ends; a new one asks for the analyst's questionnaire.
  await post({ priority: 1, request: { method: 'POST', url: '/v1/messages', bodyPatterns: [{ contains: 'tool_result' }] },
    response: sse(start() + text(0, 'Done.') + end('end_turn')) });
  await post({ priority: 5, request: { method: 'POST', url: '/v1/messages' },
    response: sse(start() + text(0, 'Working on it.') + tool(1, 'q1', 'submit_questionnaire', { coverage, questions: [] }) + end('tool_use')) });
  await post({ request: { method: 'GET', urlPattern: '/v1/models/.*' }, response: { status: 200, headers: { 'Content-Type': 'application/json' },
    jsonBody: { type: 'model', id: MODEL, display_name: 'Simulated model', created_at: '2026-07-24T00:00:00Z', max_input_tokens: 300000, max_tokens: 32000 } } });
}

// ---------------------------------------------------------------- setup
async function setup() {
  const st = { users: [], projects: [], buildProjects: [] };
  const admin = new Client(base);
  await admin.prime();
  st.adminPassword = 'Perf-' + crypto.randomBytes(9).toString('hex');
  await admin.must('setup', admin.req('POST', '/api/v1/setup', { token: process.env.AISEP_BOOTSTRAP_TOKEN, username: 'admin',
    email: 'admin@perf.example', displayName: 'Perf Admin', password: st.adminPassword }), 200, 201);
  await admin.must('login', admin.req('POST', '/api/v1/auth/login', { username: 'admin', password: st.adminPassword }), 200);
  st.adminSecret = (await admin.must('enrol', admin.req('POST', '/api/v1/auth/mfa/enrol/start', {}), 200)).secret;
  await admin.must('confirm', admin.req('POST', '/api/v1/auth/mfa/enrol/confirm', { code: totp(st.adminSecret) }), 200);
  log('admin ready');
  await simulate(0);
  await admin.must('model', admin.req('POST', '/api/v1/admin/ai/models', { modelId: MODEL, displayName: 'Simulated model' }), 200, 201);
  await admin.must('price', admin.req('POST', '/api/v1/admin/ai/prices', { modelId: MODEL, inputPerMtok: 3, outputPerMtok: 15,
    cacheWritePerMtok: 3.75, cacheReadPerMtok: 0.3 }), 200, 201);
  for (const a of await admin.must('agents', admin.req('GET', '/api/v1/admin/ai/agents'), 200)) {
    const v = (await admin.must('versions', admin.req('GET', `/api/v1/admin/ai/agents/${a.role}/versions`), 200))[0];
    await admin.must('agent ' + a.role, admin.req('POST', `/api/v1/admin/ai/agents/${a.role}/versions`, { systemPrompt: v.systemPrompt,
      allowedTools: v.allowedTools, modelId: MODEL, maxSteps: 30, maxOutputTokens: 4000, turnTimeoutSeconds: 300, notes: 'perf', activate: true }), 201);
  }
  await admin.must('image', admin.req('POST', '/api/v1/admin/sandbox-images', { name: 'shell', reference: 'aisep/base:noble', purpose: 'BUILD',
    description: 'Bash on Ubuntu 24.04' }), 200, 201);
  await admin.must('unscanned', admin.req('PUT', '/api/v1/admin/intake/scanner', { unscannedAcknowledged: true }), 200);
  log('AI simulator, agents and image ready');
  for (let i = 1; i <= 100; i++) {
    const username = 'u' + String(i).padStart(3, '0');
    const created = await admin.must('user ' + username, admin.req('POST', '/api/v1/admin/users', { username, email: `${username}@perf.example`,
      displayName: 'User ' + i, role: 'USER', capabilities: ['DEVELOPER', 'TESTER'] }), 201);
    const password = 'Pw-' + crypto.randomBytes(9).toString('hex');
    const c = new Client(base);
    await c.prime();
    await c.must('first login ' + username, c.req('POST', '/api/v1/auth/login', { username, password: created.temporaryPassword }), 200);
    await c.must('change ' + username, c.req('POST', '/api/v1/auth/password/change', { currentPassword: created.temporaryPassword, newPassword: password }), 200);
    st.users.push({ id: created.user.id, username, password });
  }
  log('100 users ready');
  for (let p = 0; p < 50; p++) {
    const owner = st.users[p];
    const c = new Client(base);
    await c.login(owner.username, owner.password);
    const project = await c.must('project', c.req('POST', '/api/v1/projects', { name: 'Perf project ' + (p + 1), autonomyMode: 'APPROVAL_BASED',
      repositoryMode: 'LOCAL' }), 201);
    const members = [];
    for (let k = 1; k <= 4; k++) {
      const m = st.users[(p + k * 11) % 100];
      if (m.id === owner.id) continue;
      await c.must('member', c.req('POST', `/api/v1/projects/${project.id}/members`, { userId: m.id, role: 'CONTRIBUTOR' }), 200, 201);
      members.push(m.username);
    }
    const disclosure = (await c.must('optins', c.req('GET', `/api/v1/projects/${project.id}/optins`), 200)).currentDisclosure.version;
    const req = await c.must('optin', c.req('POST', `/api/v1/projects/${project.id}/optins/REQ_DOCS/request`, { disclosureVersion: disclosure }), 200, 201);
    await admin.must('approve', admin.req('POST', `/api/v1/admin/optin-requests/${req.optInId}/approve`, { disclosureVersion: disclosure }), 200);
    await c.must('document', c.req('POST', `/api/v1/projects/${project.id}/documents/text`, { title: 'Vision',
      markdown: '# Ordering\n\nCustomers order ahead in the app and pay by card.' }), 201);
    st.projects.push({ id: project.id, owner: owner.username, members, version: project.version, settingsVersion: project.settings.version });
  }
  log('50 projects ready');
  for (const p of st.projects.slice(0, 4)) {
    const owner = st.users.find((u) => u.username === p.owner);
    const c = new Client(base);
    await c.login(owner.username, owner.password);
    await c.must('settings', c.req('PUT', `/api/v1/projects/${p.id}/settings`, { targetScope: ['DEVELOPMENT'], buildCommands: ['sleep 45'],
      testCommands: [], cycleLimit: 3 }, { 'If-Match': `"${p.settingsVersion}"` }), 200);
    const analysis = await c.must('analysis', c.req('POST', `/api/v1/projects/${p.id}/analysis`, { mode: 'EXTRACT' },
      { 'Idempotency-Key': crypto.randomUUID() }), 202);
    for (let i = 0; i < 120; i++) {
      const s = await c.must('session', c.req('GET', `/api/v1/agent-sessions/${analysis.sessionId}`), 200);
      if (!['QUEUED', 'RUNNING'].includes(s.status)) { log('analyst', s.status); break; }
      await sleep(500);
    }
    for (const t of ['Customers can order ahead in the app.', 'Customers can pay by card.']) {
      await c.must('requirement', c.req('POST', `/api/v1/projects/${p.id}/requirements`, { type: 'FUNCTIONAL', text: t, priority: 'MUST',
        acceptanceCriteria: 'Given a customer, when they act, then it works' }), 201);
    }
    const draft = await c.must('baseline', c.req('POST', `/api/v1/projects/${p.id}/baseline-draft`, { summary: 'Release 1' }), 200, 201);
    await c.must('decision', c.req('POST', `/api/v1/approvals/${draft.approvalId}/decision`, { decision: 'APPROVED' }), 200);
    st.buildProjects.push(p.id);
  }
  log('4 baselined projects ready');
  fs.writeFileSync(statePath, JSON.stringify(st, null, 1));
}

// ---------------------------------------------------------------- measure
async function measure() {
  const st = JSON.parse(fs.readFileSync(statePath, 'utf8'));
  const out = {};
  const u = st.users[0];
  // NFR-PERF-02: first load of the dashboard at 20 Mbps (cache disabled), then in-app navigation.
  const { chromium } = require('playwright');
  const browser = await chromium.launch();
  const fcps = []; const navs = [];
  for (let run = 0; run < 5; run++) {
    const ctx = await browser.newContext({ ignoreHTTPSErrors: true });
    const page = await ctx.newPage();
    const cdp = await ctx.newCDPSession(page);
    await cdp.send('Network.enable');
    await cdp.send('Network.setCacheDisabled', { cacheDisabled: true });
    await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: 20, downloadThroughput: 20e6 / 8, uploadThroughput: 20e6 / 8 });
    await page.goto(base + '/login');
    await page.getByLabel('Username or e-mail').fill(u.username);
    await page.getByLabel('Password').fill(u.password);
    await page.getByRole('button', { name: 'Sign in' }).click();
    await page.getByRole('heading', { name: /^Welcome/ }).waitFor();
    await page.goto(base + '/');
    await page.getByRole('heading', { name: /^Welcome/ }).waitFor();
    const fcp = await page.evaluate(() => performance.getEntriesByName('first-contentful-paint')[0]?.startTime ?? null);
    fcps.push(Math.round(fcp));
    const t0 = Date.now();
    await page.getByRole('link', { name: 'Projects', exact: true }).first().click();
    await page.getByRole('heading', { name: 'Projects' }).first().waitFor();
    await page.getByRole('table').first().waitFor().catch(() => {});
    navs.push(Date.now() - t0);
    await ctx.close();
  }
  await browser.close();
  out.perf02 = { firstContentfulPaintMs: fcps, navigationMs: navs, fcpMax: Math.max(...fcps), navMax: Math.max(...navs) };
  log('PERF-02', JSON.stringify(out.perf02));

  // NFR-PERF-04 and -03: 12 builds over the 4 baselined projects with the limit of 4; every job event on
  // the requester's stream is timed against the event's server time.
  const owner = st.users.find((x) => x.username === st.projects[0].owner);
  const c = new Client(base);
  await c.login(owner.username, owner.password);
  const delays = [];
  const controller = new AbortController();
  // The stream first replays recent events; only events created after it opened are timed.
  const streamOpened = Date.now();
  const stream = (async () => {
    const res = await c.req('GET', '/api/v1/events/stream', undefined, { Accept: 'text/event-stream' }, true);
    const reader = res.body.getReader(); const dec = new TextDecoder(); let buf = '';
    while (!controller.signal.aborted) {
      const { value, done } = await reader.read(); if (done) break;
      buf += dec.decode(value, { stream: true });
      let i;
      while ((i = buf.indexOf('\n\n')) >= 0) {
        const block = buf.slice(0, i); buf = buf.slice(i + 2);
        const data = block.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5)).join('');
        if (!data) continue;
        try { const e = JSON.parse(data); if (e.createdAt && e.jobId && Date.parse(e.createdAt) >= streamOpened) delays.push(Date.now() - Date.parse(e.createdAt)); } catch { /* keep-alive */ }
      }
    }
  })().catch(() => {});
  // All four build projects belong to different owners; the owner of project 1 is a member of none of
  // the others, so builds are requested by each project's owner.
  const jobs = [];
  for (let round = 0; round < 3; round++) {
    for (const pid of st.buildProjects) {
      const p = st.projects.find((x) => x.id === pid);
      const o = st.users.find((x) => x.username === p.owner);
      const oc = new Client(base); await oc.login(o.username, o.password);
      const r = await oc.must('build', oc.req('POST', `/api/v1/projects/${pid}/builds`, {}, { 'Idempotency-Key': crypto.randomUUID() }), 202);
      jobs.push({ jobId: r.jobId, client: oc });
    }
  }
  // Builds of one project run one at a time in its working copy, so the queue drains in three waves.
  const views = [];
  for (const j of jobs) {
    for (;;) {
      const v = await j.client.must('job', j.client.req('GET', `/api/v1/jobs/${j.jobId}`), 200);
      if (['SUCCEEDED', 'FAILED', 'CANCELLED', 'CANCELLED_PERMISSION'].includes(v.status)) { views.push(v); break; }
      await sleep(2000);
    }
  }
  controller.abort();
  const dispatch = [];
  for (const v of views) {
    const started = Date.parse(v.startedAt);
    const freed = views.map((w) => Date.parse(w.finishedAt)).filter((f) => f <= started && f >= Date.parse(v.createdAt)).sort((a, b) => b - a)[0];
    if (freed !== undefined) dispatch.push(started - freed);
  }
  out.perf04 = { builds: views.length, statuses: views.map((v) => v.status), waited: dispatch.length, dispatchMs: dispatch,
    p95: dispatch.length ? pct(dispatch, 95) : null };
  log('PERF-04', JSON.stringify(out.perf04));
  await stream;
  out.perf03 = { events: delays.length, p95Ms: delays.length ? pct(delays, 95) : null, maxMs: delays.length ? Math.max(...delays) : null };
  log('PERF-03', JSON.stringify(out.perf03));

  // NFR-PERF-05: a 50 MB text document accepted and queued for parsing.
  const p = st.projects[10];
  const o = st.users.find((x) => x.username === p.owner);
  const uc = new Client(base); await uc.login(o.username, o.password);
  const line = 'Customers order coffee ahead and pay by card at pickup time. ';
  const size = 50 * 1024 * 1024 - 1024;
  const content = Buffer.alloc(size, line);
  const times = [];
  for (let run = 0; run < 3; run++) {
    const form = new FormData();
    form.append('file', new Blob([content], { type: 'text/plain' }), `large-${run}.txt`);
    const t0 = Date.now();
    const r = await uc.req('POST', `/api/v1/projects/${p.id}/documents`, form);
    times.push({ ms: Date.now() - t0, status: r.status, parse: r.body?.parseStatus });
    if (r.status !== 201) throw new Error('upload ' + r.status + ' ' + r.text.slice(0, 200));
  }
  out.perf05 = { bytes: size, runs: times, maxMs: Math.max(...times.map((t) => t.ms)) };
  log('PERF-05', JSON.stringify(out.perf05));
  fs.writeFileSync(statePath.replace(/\.json$/, '-measure.json'), JSON.stringify(out, null, 1));
}

// ---------------------------------------------------------------- drive (NFR-CAP-01)
async function drive() {
  const st = JSON.parse(fs.readFileSync(statePath, 'utf8'));
  const duration = Number(process.env.DURATION || 3600) * 1000;
  await simulate(Number(process.env.TURN_DELAY_MS || 20000));
  const clients = {};
  const as = async (username) => { if (!clients[username]) { const u = st.users.find((x) => x.username === username); const c = new Client(base); await c.login(u.username, u.password); clients[username] = c; } return clients[username]; };
  const agentProjects = st.projects.slice(10, 30);
  const sessions = new Map(); const builds = new Map();
  const finished = { sessions: {}, builds: {}, failures: [] };
  let peakSessions = 0; let peakBuilds = 0; const samples = [];
  const t0 = Date.now(); let next = 0;
  while (Date.now() - t0 < duration) {
    // Poll running work.
    for (const [id, s] of [...sessions]) {
      const v = await s.client.req('GET', `/api/v1/agent-sessions/${id}`);
      if (v.status === 401) { delete clients[s.user]; continue; }
      if (v.status === 200 && !['QUEUED', 'RUNNING', 'PAUSED_CHILD', 'SUSPENDED'].includes(v.body.status)) {
        finished.sessions[v.body.status] = (finished.sessions[v.body.status] || 0) + 1;
        if (!['COMPLETED', 'SUCCEEDED'].includes(v.body.status)) finished.failures.push({ kind: 'session', id, status: v.body.status, reason: v.body.statusReason ?? v.body.outcome ?? null });
        sessions.delete(id);
      }
    }
    for (const [id, b] of [...builds]) {
      const v = await b.client.req('GET', `/api/v1/jobs/${id}`);
      if (v.status === 200 && ['SUCCEEDED', 'FAILED', 'CANCELLED', 'CANCELLED_PERMISSION'].includes(v.body.status)) {
        finished.builds[v.body.status] = (finished.builds[v.body.status] || 0) + 1;
        if (v.body.status !== 'SUCCEEDED') finished.failures.push({ kind: 'build', id, status: v.body.status, code: v.body.errorCode, message: v.body.errorMessage });
        builds.delete(id);
      }
    }
    // Keep 10 agent sessions and 4 builds going.
    while (sessions.size < 10) {
      const p = agentProjects[next++ % agentProjects.length];
      const c = await as(p.owner);
      const r = await c.req('POST', `/api/v1/projects/${p.id}/agents/REQUIREMENTS_ANALYST/sessions`, { goal: 'Review the requirement documents.' },
        { 'Idempotency-Key': crypto.randomUUID() });
      if (r.status !== 202) { finished.failures.push({ kind: 'session-start', status: r.status, body: r.text.slice(0, 200) }); break; }
      sessions.set(r.body.sessionId, { client: c, user: p.owner });
    }
    for (const pid of st.buildProjects) {
      if ([...builds.values()].some((b) => b.pid === pid)) continue;
      const p = st.projects.find((x) => x.id === pid);
      const c = await as(p.owner);
      const r = await c.req('POST', `/api/v1/projects/${pid}/builds`, {}, { 'Idempotency-Key': crypto.randomUUID() });
      if (r.status !== 202) { finished.failures.push({ kind: 'build-start', status: r.status, body: r.text.slice(0, 200) }); continue; }
      builds.set(r.body.jobId, { client: c, pid });
    }
    const running = await (await as(st.projects[10].owner)).req('GET', '/api/v1/system/info');
    peakSessions = Math.max(peakSessions, sessions.size); peakBuilds = Math.max(peakBuilds, builds.size);
    samples.push({ t: Math.round((Date.now() - t0) / 1000), sessions: sessions.size, builds: builds.size, info: running.status });
    if (samples.length % 30 === 0) log('CAP sample', JSON.stringify(samples[samples.length - 1]), JSON.stringify(finished.sessions), JSON.stringify(finished.builds));
    await sleep(2000);
  }
  const report = { durationS: Math.round((Date.now() - t0) / 1000), peakSessions, peakBuilds, finished,
    minSessionsAfterWarmup: Math.min(...samples.filter((s) => s.t > 60).map((s) => s.sessions)),
    minBuildsAfterWarmup: Math.min(...samples.filter((s) => s.t > 60).map((s) => s.builds)) };
  log('CAP-01', JSON.stringify(report));
  fs.writeFileSync(statePath.replace(/\.json$/, '-drive.json'), JSON.stringify(report, null, 1));
}

({ setup, measure, drive })[process.argv[2]]().catch((e) => { console.error('FAILED', e); process.exit(1); });
