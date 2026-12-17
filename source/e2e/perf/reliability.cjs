// Phase 6 S5 fault injection on the installed AI-SEP of the S4 run (same STATE, simulator and hosts).
//   kill    NFR-REL-01: with 10 jobs running (4 builds, 6 agent sessions), kill -9 the JAR; systemd
//           restarts it. Every job must resume or end cleanly within 2 minutes of the restart, with no
//           job lost, no sandbox run started twice for one job and no sandbox container left over.
//   outage  NFR-REL-02: the simulated AI provider answers 529 for OUTAGE_S seconds (default 600) while
//           5 agent sessions run. No job may be lost: they retry with backoff, then pause with a visible
//           cause; after the outage they are resumed and complete.
// Usage: NODE_TLS_REJECT_UNAUTHORIZED=0 AISEP_URL=... SIM=... STATE=... node reliability.cjs kill|outage
const fs = require('fs');
const crypto = require('crypto');
const { execFileSync } = require('child_process');
const { Client } = require('./client.cjs');
const base = process.env.AISEP_URL;
const sim = process.env.SIM;
const st = JSON.parse(fs.readFileSync(process.env.STATE, 'utf8'));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (...a) => console.log(new Date().toISOString(), ...a);
const TERMINAL = ['SUCCEEDED', 'FAILED', 'CANCELLED', 'CANCELLED_PERMISSION'];
const sh = (...args) => execFileSync('docker', ['exec', 'app1', 'bash', '-c', args.join(' ')], { encoding: 'utf8' }).trim();
const sql = (q) => sh(`runuser -u postgres -- psql -d aisep -Atc "${q}"`);

async function owner(project) {
  const u = st.users.find((x) => x.username === project.owner);
  const c = new Client(base); await c.login(u.username, u.password); return c;
}
async function simulate(mode, delayMs) {
  await fetch(`${sim}/__admin/mappings/reset`, { method: 'POST' });
  const post = (m) => fetch(`${sim}/__admin/mappings`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(m) });
  if (mode === 'down') {
    await post({ request: { method: 'POST', url: '/v1/messages' }, response: { status: 529, headers: { 'Content-Type': 'application/json' },
      jsonBody: { type: 'error', error: { type: 'overloaded_error', message: 'Overloaded' } } } });
    return;
  }
  const ev = (type, data) => `event: ${type}\ndata: ${JSON.stringify(data)}\n\n`;
  const body = ev('message_start', { type: 'message_start', message: { id: 'msg_' + crypto.randomUUID(), type: 'message', role: 'assistant', model: 'sim-model-1',
    content: [], stop_reason: null, usage: { input_tokens: 100, output_tokens: 1 } } })
    + ev('content_block_start', { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } })
    + ev('content_block_delta', { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: 'Done.' } })
    + ev('content_block_stop', { type: 'content_block_stop', index: 0 })
    + ev('message_delta', { type: 'message_delta', delta: { stop_reason: 'end_turn' }, usage: { output_tokens: 20 } }) + ev('message_stop', { type: 'message_stop' });
  await post({ request: { method: 'POST', url: '/v1/messages' }, response: { status: 200, headers: { 'Content-Type': 'text/event-stream' }, body, fixedDelayMilliseconds: delayMs } });
}
async function startSessions(n, projects) {
  const started = [];
  for (let i = 0; i < n; i++) {
    const p = projects[i % projects.length]; const c = await owner(p);
    const r = await c.must('session', c.req('POST', `/api/v1/projects/${p.id}/agents/REQUIREMENTS_ANALYST/sessions`, { goal: 'Summarise the documents.' },
      { 'Idempotency-Key': crypto.randomUUID() }), 202);
    started.push({ kind: 'session', jobId: r.jobId, sessionId: r.sessionId, client: c, project: p.id });
  }
  return started;
}

async function kill() {
  await simulate('up', 40000);
  const jobs = [];
  for (const pid of st.buildProjects) {
    const p = st.projects.find((x) => x.id === pid); const c = await owner(p);
    const r = await c.must('build', c.req('POST', `/api/v1/projects/${pid}/builds`, {}, { 'Idempotency-Key': crypto.randomUUID() }), 202);
    jobs.push({ kind: 'build', jobId: r.jobId, runId: r.runId, client: c, project: pid });
  }
  jobs.push(...await startSessions(6, st.projects.slice(30, 36)));
  for (;;) {
    const running = Number(sql(`select count(*) from jobs where status='RUNNING' and id in (${jobs.map((j) => `'${j.jobId}'`).join(',')})`));
    if (running >= 10) break;
    await sleep(1000);
  }
  log('10 jobs running; kill -9 the JAR');
  const pid = sh("systemctl show -p MainPID --value ai-sep");
  sh(`kill -9 ${pid}`);
  const killedAt = Date.now();
  for (;;) {
    await sleep(1000);
    try { if (sh("curl -sk -o /dev/null -w '%{http_code}' https://127.0.0.1:8443/actuator/health/readiness") === '200') break; } catch { /* starting */ }
  }
  const readyAt = Date.now();
  log('restarted and ready after', Math.round((readyAt - killedAt) / 1000), 's');
  const deadline = readyAt + 120000;
  let views = [];
  while (Date.now() < deadline) {
    views = jobs.map((j) => ({ ...j, row: sql(`select status||'|'||attempt||'|'||coalesce(error_code,'')||'|'||coalesce(started_at::text,'') from jobs where id='${j.jobId}'`) }));
    const settled = views.every((v) => { const [status, , , startedAt] = v.row.split('|'); return TERMINAL.includes(status) || (status === 'RUNNING' && Date.parse(startedAt.replace(' ', 'T')) >= killedAt - 1000); });
    if (settled) break;
    await sleep(2000);
  }
  const settledAfter = Math.round((Date.now() - readyAt) / 1000);
  const report = views.map((v) => ({ kind: v.kind, job: v.jobId, row: v.row }));
  log('KILL settled', settledAfter, 's after ready', JSON.stringify(report));
  // Let everything finish, then check for duplicates and leftovers.
  for (;;) {
    const open = Number(sql(`select count(*) from jobs where status not in ('SUCCEEDED','FAILED','CANCELLED','CANCELLED_PERMISSION') and id in (${jobs.map((j) => `'${j.jobId}'`).join(',')})`));
    if (open === 0) break;
    await sleep(3000);
  }
  const final = sql(`select type, status, error_code, count(*) from jobs where id in (${jobs.map((j) => `'${j.jobId}'`).join(',')}) group by 1,2,3`);
  const runsPerJob = sql(`select coalesce(max(c),0) from (select job_id, count(*) c from sandbox_runs where job_id in (${jobs.map((j) => `'${j.jobId}'`).join(',')}) group by 1) x`);
  const leftovers = execFileSync('docker', ['ps', '-a', '--filter', 'label=aisep.managed=true', '--format', '{{.Names}} {{.Status}}'], { encoding: 'utf8' }).trim();
  log('KILL final', JSON.stringify({ final, maxSandboxRunsPerJob: runsPerJob, leftoverContainers: leftovers || 'none', settledAfterReadyS: settledAfter }));
}

async function outage() {
  const outageMs = Number(process.env.OUTAGE_S || 600) * 1000;
  await simulate('down');
  const t0 = Date.now();
  log('provider down (529) for', outageMs / 1000, 's');
  const jobs = await startSessions(5, st.projects.slice(36, 41));
  const seen = {};
  while (Date.now() - t0 < outageMs) {
    for (const j of jobs) {
      const s = await j.client.req('GET', `/api/v1/agent-sessions/${j.sessionId}`);
      const v = await j.client.req('GET', `/api/v1/jobs/${j.jobId}`);
      const key = `${s.body?.status}/${v.body?.status}`;
      if (seen[j.sessionId] !== key) { seen[j.sessionId] = key; log('session', j.sessionId.slice(-6), key, s.body?.detail ?? '', `${Math.round((Date.now() - t0) / 1000)}s`); }
    }
    await sleep(5000);
  }
  const during = jobs.map((j) => seen[j.sessionId]);
  await simulate('up', 0);
  log('provider back; resuming paused jobs');
  for (const j of jobs) {
    const v = await j.client.req('GET', `/api/v1/jobs/${j.jobId}`);
    if (v.body.status.startsWith('PAUSED')) await j.client.must('resume', j.client.req('POST', `/api/v1/jobs/${j.jobId}/resume`, {}), 200, 202, 204);
  }
  const outcome = [];
  for (const j of jobs) {
    for (let i = 0; i < 120; i++) {
      const s = await j.client.req('GET', `/api/v1/agent-sessions/${j.sessionId}`);
      if (!['QUEUED', 'RUNNING', 'PAUSED_PROVIDER'].includes(s.body.status)) { outcome.push(s.body.status); break; }
      await sleep(1000);
    }
  }
  const retries = sql(`select count(*) from job_events where event_type='agent.retry' and job_id in (${jobs.map((j) => `'${j.jobId}'`).join(',')})`);
  log('OUTAGE result', JSON.stringify({ duringOutage: during, retryEvents: Number(retries), afterResume: outcome }));
}

({ kill, outage })[process.argv[2]]().catch((e) => { console.error('FAILED', e); process.exit(1); });
