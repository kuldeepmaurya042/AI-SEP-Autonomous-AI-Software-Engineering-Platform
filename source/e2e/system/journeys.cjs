// Phase 6 S3: system journeys per role on an installed AI-SEP (HTTPS, fresh database), in real Chromium,
// with axe-core (WCAG 2.1 A/AA, colour contrast included) on every main screen each role can open
// (NFR-USE-01). Roles: Administrator, Owner (Developer capability), Tester (Tester capability, project
// contributor), Viewer (no capability, project viewer).
//   Administrator: setup with MFA, every administration screen, creates the three users.
//   Owner: first sign-in with the temporary password, creates a project, writes requirements, adds the
//          members, opens every workspace section, the dashboard and the notification centre.
//   Tester and Viewer: open every section they may see; the Viewer is offered no edit actions, and
//          disabled actions say why (NFR-USE-02).
// Usage: AISEP_URL=https://host:8443 AISEP_BOOTSTRAP_TOKEN=... AISEP_AXE=<axe.min.js> [AISEP_SHOTS=dir]
//        node journeys.cjs        Prints one line per screen; exits non-zero on any failure.
const { chromium } = require('playwright');
const crypto = require('crypto');
const base = process.env.AISEP_URL;
const shots = process.env.AISEP_SHOTS || '.';
const axePath = process.env.AISEP_AXE;
const pw = (p) => p + '-' + crypto.randomBytes(9).toString('hex');
const checked = [];

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

// axe-core is injected as a script; the test browser context bypasses the app's strict CSP for that only.
async function session(browser) {
  const page = await (await browser.newContext({ ignoreHTTPSErrors: true, bypassCSP: true })).newPage();
  const call = (method, url, body) => page.evaluate(async ([m, u, b]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf) },
      body: b ? JSON.stringify(b) : undefined });
    const text = await r.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* not JSON */ }
    return { status: r.status, body: json, text };
  }, [method, url, body]);
  const must = async (label, p, ...ok) => { const r = await p; if (!ok.includes(r.status)) throw new Error(`${label}: ${r.status} ${r.text.slice(0, 300)}`); return r.body; };
  return { page, call, must };
}

async function axeCheck(page, role, label) {
  await page.waitForLoadState('networkidle');
  await page.addScriptTag({ path: axePath });
  const r = await page.evaluate(async () => {
    const x = await window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } });
    return { violations: x.violations.map((v) => ({ id: v.id, impact: v.impact, nodes: v.nodes.map((n) => n.target.join(' ')).slice(0, 5) })),
      passes: x.passes.length };
  });
  const name = `${role}: ${label}`;
  checked.push({ screen: name, violations: r.violations.length });
  console.log('AXE', name, '| violations', r.violations.length, '| rules passed', r.passes, r.violations.length ? JSON.stringify(r.violations) : '');
  await page.screenshot({ path: `${shots}/s3-${role}-${label.replace(/[^a-z0-9]+/gi, '-').toLowerCase()}.png`, fullPage: true });
  if (r.violations.some((v) => v.impact === 'critical' || v.impact === 'serious')) throw new Error('Critical or serious accessibility violations on ' + name);
}

async function firstSignIn(page, username, temp, password) {
  await page.goto(base + '/login');
  await page.getByLabel('Username or e-mail').fill(username);
  await page.getByLabel('Password').fill(temp);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await page.getByRole('heading', { name: 'Change your password' }).waitFor();
  await page.getByLabel('Current password').fill(temp);
  await page.getByLabel('New password', { exact: true }).fill(password);
  await page.getByLabel('Repeat new password').fill(password);
  await page.getByRole('button', { name: /Change password/ }).click();
  await page.getByRole('heading', { name: /^Welcome/ }).waitFor();
}

async function visitSections(page, role, projectId) {
  await page.goto(`${base}/projects/${projectId}`);
  const nav = page.getByRole('navigation', { name: 'Project sections' });
  await nav.waitFor();
  const labels = (await nav.getByRole('link').allTextContents()).map((s) => s.trim()).filter(Boolean);
  console.log('SECTIONS', role, labels.length, labels.join(' | '));
  for (const label of labels) {
    await nav.getByRole('link', { name: label, exact: true }).click();
    await page.waitForLoadState('networkidle');
    await axeCheck(page, role, 'project ' + label);
  }
  return labels;
}

(async () => {
  const browser = await chromium.launch();
  const step = (m) => console.log('STEP', m);

  // ------------------------------------------------------------------ Administrator
  const A = await session(browser);
  const adminPw = pw('Admin');
  await A.page.goto(base + '/setup');
  await axeCheck(A.page, 'anonymous', 'setup');
  await A.page.getByLabel('Setup token').fill(process.env.AISEP_BOOTSTRAP_TOKEN);
  await A.page.getByLabel('Username').fill('admin');
  await A.page.getByLabel('E-mail').fill('admin@system.example');
  await A.page.getByLabel('Display name').fill('System Admin');
  await A.page.getByLabel('Password').fill(adminPw);
  await A.page.getByRole('button', { name: 'Create administrator' }).click();
  await A.page.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  await axeCheck(A.page, 'anonymous', 'sign-in');
  await A.page.getByLabel('Username or e-mail').fill('admin');
  await A.page.getByLabel('Password').fill(adminPw);
  await A.page.getByRole('button', { name: 'Sign in' }).click();
  await A.page.getByText('Or enter this key manually').waitFor();
  await axeCheck(A.page, 'admin', 'MFA enrolment');
  await A.page.getByLabel('6-digit code').fill(totp((await A.page.locator('code').textContent()).trim()));
  await A.page.getByRole('button', { name: 'Turn on' }).click();
  await A.page.getByRole('button', { name: 'I have saved them' }).click();
  await A.page.getByRole('heading', { name: /^Welcome/ }).waitFor();
  await axeCheck(A.page, 'admin', 'home');
  step('administrator signed in with MFA');
  for (const [path, label] of [['/admin', 'administration dashboard'], ['/admin/users', 'users'], ['/admin/security', 'security'],
    ['/admin/execution', 'execution'], ['/admin/document-templates', 'document templates'], ['/admin/ai', 'AI'],
    ['/admin/governance', 'governance'], ['/admin/settings', 'settings'], ['/admin/integrations', 'integrations'],
    ['/admin/audit', 'audit'], ['/about', 'about'], ['/notifications', 'notifications']]) {
    await A.page.goto(base + path);
    await A.page.locator('main h1, main h2').first().waitFor();
    await axeCheck(A.page, 'admin', label);
  }
  const users = {};
  for (const [name, caps] of [['olivia', ['DEVELOPER']], ['tariq', ['TESTER']], ['vera', []]]) {
    const created = await A.must('create ' + name, A.call('POST', '/api/v1/admin/users', { username: name, email: `${name}@system.example`,
      displayName: name[0].toUpperCase() + name.slice(1), role: 'USER', capabilities: caps }), 201);
    users[name] = { id: created.user.id, temp: created.temporaryPassword, password: pw('User') };
  }
  await A.page.goto(`${base}/admin/users/${users.olivia.id}`);
  await A.page.getByRole('heading', { name: /Olivia/ }).first().waitFor();
  await axeCheck(A.page, 'admin', 'user detail');
  step('three users created');

  // ------------------------------------------------------------------ Owner
  const O = await session(browser);
  await firstSignIn(O.page, 'olivia', users.olivia.temp, users.olivia.password);
  await axeCheck(O.page, 'owner', 'home');
  await O.page.goto(base + '/projects');
  await O.page.getByRole('button', { name: 'New project' }).click();
  const dialog = O.page.getByRole('dialog');
  await dialog.getByLabel('Name').fill('Coffee shop');
  await axeCheck(O.page, 'owner', 'new project dialog');
  await dialog.getByRole('button', { name: /Create/ }).click();
  await O.page.getByRole('navigation', { name: 'Project sections' }).waitFor();
  const projectId = O.page.url().split('/projects/')[1].split('/')[0];
  for (const [u, role] of [['tariq', 'CONTRIBUTOR'], ['vera', 'VIEWER']]) {
    await O.must('member ' + u, O.call('POST', `/api/v1/projects/${projectId}/members`, { userId: users[u].id, role }), 200, 201);
  }
  await O.page.goto(`${base}/projects/${projectId}/documents`);
  await O.page.getByRole('button', { name: 'Write requirements' }).click();
  await O.page.getByLabel(/Title/).fill('Scope');
  await O.page.getByLabel('Markdown').fill('# Scope\n\n- Customers can order coffee online.\n- Orders are confirmed by e-mail.');
  await axeCheck(O.page, 'owner', 'requirements editor');
  await O.page.getByRole('button', { name: 'Save' }).click();
  await O.page.getByRole('button', { name: 'Scope.md' }).first().waitFor();
  step('project created, members added, requirements written');
  const ownerSections = await visitSections(O.page, 'owner', projectId);
  await O.page.goto(base + '/projects');
  await axeCheck(O.page, 'owner', 'projects');
  await O.page.goto(base + '/notifications');
  await axeCheck(O.page, 'owner', 'notifications');

  // ------------------------------------------------------------------ Tester
  const T = await session(browser);
  await firstSignIn(T.page, 'tariq', users.tariq.temp, users.tariq.password);
  await axeCheck(T.page, 'tester', 'home');
  const testerSections = await visitSections(T.page, 'tester', projectId);

  // ------------------------------------------------------------------ Viewer
  const V = await session(browser);
  await firstSignIn(V.page, 'vera', users.vera.temp, users.vera.password);
  await axeCheck(V.page, 'viewer', 'home');
  const viewerSections = await visitSections(V.page, 'viewer', projectId);
  await V.page.goto(`${base}/projects/${projectId}/documents`);
  const writeButtons = await V.page.getByRole('button', { name: 'Write requirements' }).count();
  if (writeButtons !== 0) throw new Error('the viewer is offered "Write requirements"');
  const note = await V.page.getByText(/Adding documents/).first().textContent().catch(() => '');
  console.log('VIEWER NOTE', JSON.stringify(note));
  if (!note) throw new Error('the viewer is not told why documents cannot be added');
  const adminAsViewer = await V.call('GET', '/api/v1/admin/users');
  if (adminAsViewer.status !== 403) throw new Error('viewer reached the administration API: ' + adminAsViewer.status);

  console.log('SUMMARY screens', checked.length, 'with violations', checked.filter((c) => c.violations > 0).length,
    '| sections owner', ownerSections.length, 'tester', testerSections.length, 'viewer', viewerSections.length);
  await browser.close();
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
