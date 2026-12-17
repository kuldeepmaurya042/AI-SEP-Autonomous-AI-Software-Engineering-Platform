// Client side of the M18 install and restore drill (e2e/drill/run-drill.sh). Talks to a freshly
// installed AI-SEP over HTTPS (self-signed certificate) like a browser would.
//   seed:   first administrator with MFA, accept unscanned uploads, register the base sandbox image,
//           check the execution host, create two projects with documents; writes the facts to verify.
//   verify: signs in with the same password and TOTP secret on the restored host and checks that every
//           seeded fact is there, file contents match, and the audit chain is intact.
// Usage: AISEP_URL=https://host:8443 DRILL_STATE=state.json [AISEP_BOOTSTRAP_TOKEN=...] [DRILL_BULK_MB=n]
//        node drill-client.cjs seed|verify
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const base = process.env.AISEP_URL;
const statePath = process.env.DRILL_STATE;
const mode = process.argv[2];

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

// axe-core is injected as a script; the test browser context bypasses the app's strict CSP for that only.

async function session(browser) {
  const page = await (await browser.newContext({ ignoreHTTPSErrors: true })).newPage();
  const call = (method, url, body, headers) => page.evaluate(async ([m, u, b, h]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf), ...(h || {}) },
      body: b ? JSON.stringify(b) : undefined });
    const text = await r.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* not JSON */ }
    return { status: r.status, body: json, text };
  }, [method, url, body, headers]);
  const must = (label, r, ...ok) => { if (!ok.includes(r.status)) throw new Error(`${label}: ${r.status} ${r.text.slice(0, 300)}`); return r.body; };
  return { page, call, must };
}

async function signIn(page, username, password, secret) {
  await page.goto(base + '/login');
  await page.getByLabel('Username or e-mail').fill(username);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  // The server never accepts the same 30-second step twice (replay protection), and successive
  // drill steps can sign in within one step, so wait for a step this client has not used yet.
  const usedPath = statePath + '.totp-step';
  const used = fs.existsSync(usedPath) ? Number(fs.readFileSync(usedPath, 'utf8')) : -1;
  while (Math.floor(Date.now() / 30000) <= used) await new Promise((r) => setTimeout(r, 1000));
  fs.writeFileSync(usedPath, String(Math.floor(Date.now() / 30000)));
  await page.getByLabel('Verification code').fill(totp(secret));
  await page.locator('button[type=submit]').click();
  try {
    await page.getByRole('heading', { name: /^Welcome/ }).waitFor();
  } catch (e) {
    // Leave evidence of what the browser saw instead of only a timeout.
    console.error('SIGN-IN PAGE', page.url(), (await page.locator('body').innerText()).slice(0, 1500));
    if (process.env.DRILL_SHOTS) await page.screenshot({ path: process.env.DRILL_SHOTS + '/sign-in-failure.png', fullPage: true });
    throw e;
  }
}

async function seed(browser) {
  const { page, call, must } = await session(browser);
  const password = 'Drill-' + crypto.randomBytes(9).toString('hex');
  await page.goto(base + '/setup');
  await page.getByLabel('Setup token').fill(process.env.AISEP_BOOTSTRAP_TOKEN);
  await page.getByLabel('Username').fill('admin');
  await page.getByLabel('E-mail').fill('admin@drill.example');
  await page.getByLabel('Display name').fill('Drill Admin');
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Create administrator' }).click();
  await page.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  await page.getByLabel('Username or e-mail').fill('admin');
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await page.getByText('Or enter this key manually').waitFor();
  const secret = (await page.locator('code').textContent()).trim();
  fs.writeFileSync(statePath + '.totp-step', String(Math.floor(Date.now() / 30000)));
  await page.getByLabel('6-digit code').fill(totp(secret));
  await page.getByRole('button', { name: 'Turn on' }).click();
  await page.getByRole('button', { name: 'I have saved them' }).click();
  await page.getByRole('heading', { name: /^Welcome/ }).waitFor();
  console.log('SEED administrator created with two-step verification over HTTPS');

  must('scanner', await call('PUT', '/api/v1/admin/intake/scanner', { unscannedAcknowledged: true }), 200);
  const image = must('image', await call('POST', '/api/v1/admin/sandbox-images', { name: 'shell', reference: 'aisep/base:noble',
    purpose: 'BUILD', description: 'Ubuntu base' }), 201);
  const exec = must('exec status', await call('GET', '/api/v1/admin/execution/status'), 200);
  console.log('SEED execution host', JSON.stringify(exec));
  if (!exec.engineAvailable && !exec.available) throw new Error('execution host not reachable: ' + JSON.stringify(exec));

  const projects = [];
  const bulkMb = Number(process.env.DRILL_BULK_MB || '0');
  // Each project's documents may use at most 500 MB by default (project quota), so large volumes
  // are spread over more projects of at most 400 MB each.
  const projectCount = Math.max(2, Math.ceil(bulkMb / 400));
  const names = ['Coffee shop', 'Tea house'];
  for (let k = 3; k <= projectCount; k++) names.push(`Archive ${k}`);
  for (const name of names) {
    const p = must('project', await call('POST', '/api/v1/projects', { name, autonomyMode: 'APPROVAL_BASED', repositoryMode: 'LOCAL' }), 201);
    must('text', await call('POST', `/api/v1/projects/${p.id}/documents/text`, { title: `${name} vision`,
      markdown: `# ${name}\n\nCustomers order ahead and pay by card.` }), 201);
    // File uploads (multipart) of random text, so storage holds real data to back up and compare.
    const files = [];
    const count = Math.max(1, Math.round(bulkMb / projectCount / 40));
    for (let i = 0; i < count; i++) {
      const sizeMb = bulkMb > 0 ? 40 : 1;
      const r = await page.evaluate(async ([pid, mb, idx]) => {
        const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
        const chunk = new Uint8Array(1024 * 1024);
        const parts = [];
        const letters = 'abcdefghijklmnopqrstuvwxyz \n';
        for (let m = 0; m < mb; m++) {
          for (let o = 0; o < chunk.length; o += 65536) crypto.getRandomValues(chunk.subarray(o, o + 65536));
          parts.push(Array.from(chunk, (b) => letters[b % letters.length]).join(''));
        }
        const blob = new Blob(parts, { type: 'text/plain' });
        const digest = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())),
          (b) => b.toString(16).padStart(2, '0')).join('');
        const form = new FormData();
        form.append('file', blob, `notes-${idx}.txt`);
        const res = await fetch(`/api/v1/projects/${pid}/documents`, { method: 'POST', credentials: 'same-origin', body: form,
          headers: { 'X-XSRF-TOKEN': decodeURIComponent(csrf) } });
        return { status: res.status, body: await res.json().catch(() => null), digest };
      }, [p.id, sizeMb, i]);
      if (r.status !== 201) throw new Error('upload ' + r.status + ' ' + JSON.stringify(r.body));
      const docId = r.body.documentId;
      files.push({ docId, sha256: r.digest, mb: sizeMb });
    }
    projects.push({ id: p.id, key: p.key, name, files });
  }
  const audit = must('audit', await call('GET', '/api/v1/admin/audit?eventType=PROJECT_CREATED'), 200);
  fs.writeFileSync(statePath, JSON.stringify({ password, secret, imageId: image.id, projects, auditProjects: audit.total }, null, 2), { mode: 0o600 });
  console.log('SEED projects', projects.map((p) => `${p.key} (${p.files.length} files)`).join(', '));
}

async function verify(browser) {
  const state = JSON.parse(fs.readFileSync(statePath, 'utf8'));
  const { page, call, must } = await session(browser);
  await signIn(page, 'admin', state.password, state.secret);
  console.log('VERIFY signed in with the original password and TOTP secret');
  const list = must('projects', await call('GET', '/api/v1/projects?size=100'), 200);
  const items = list.items ?? list;
  for (const p of state.projects) {
    if (!items.some((x) => x.id === p.id)) throw new Error('project missing after restore: ' + p.key);
    for (const f of p.files) {
      const digest = await page.evaluate(async ([doc]) => {
        const r = await fetch(`/api/v1/documents/${doc}/versions/1/original`, { credentials: 'same-origin' });
        if (r.status !== 200) return 'HTTP ' + r.status;
        return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await r.arrayBuffer())),
          (b) => b.toString(16).padStart(2, '0')).join('');
      }, [f.docId]);
      if (digest !== f.sha256) throw new Error(`document ${f.docId} differs after restore: ${digest}`);
    }
    console.log(`VERIFY ${p.key}: present, ${p.files.length} file(s) identical (SHA-256)`);
  }
  const images = must('images', await call('GET', '/api/v1/admin/sandbox-images'), 200);
  if (!images.some((i) => i.id === state.imageId)) throw new Error('sandbox image registration missing');
  const audit = must('audit', await call('GET', '/api/v1/admin/audit?eventType=PROJECT_CREATED'), 200);
  if (audit.total !== state.auditProjects) throw new Error('audit records differ');
  const chain = must('verify', await call('POST', '/api/v1/admin/audit/verify', {}), 200);
  if (!chain.intact) throw new Error('audit chain broken at ' + chain.firstBrokenSeq);
  console.log(`VERIFY audit chain intact (${chain.recordsChecked} records)`);
  const exec = must('exec status', await call('GET', '/api/v1/admin/execution/status'), 200);
  console.log('VERIFY execution host', JSON.stringify(exec));
}

// After audit records are archived: the remaining records still form an intact chain.
async function chain(browser) {
  const state = JSON.parse(fs.readFileSync(statePath, 'utf8'));
  const { page, call, must } = await session(browser);
  await signIn(page, 'admin', state.password, state.secret);
  const result = must('verify', await call('POST', '/api/v1/admin/audit/verify', {}), 200);
  if (!result.intact) throw new Error('audit chain broken at ' + result.firstBrokenSeq);
  console.log(`CHAIN intact after archiving (${result.recordsChecked} records checked)`);
}

(async () => {
  const browser = await chromium.launch();
  if (mode === 'seed') await seed(browser);
  else if (mode === 'verify') await verify(browser);
  else if (mode === 'chain') await chain(browser);
  else throw new Error('mode must be seed or verify');
  await browser.close();
  console.log('DONE', mode);
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
