// Browser smoke test of M17 dashboards and notifications against a running AI-SEP on a fresh database.
// Admin (setup + MFA) opens the administration dashboard (12 indicators) and creates a user. The user
// changes the password and sees the user dashboard (10 panels). An administrator action reaches the
// user's notification centre live over the event stream, without a reload; the user opens it, reads it
// and visits the notification settings. Every dashboard and notification screen is checked with axe-core
// (WCAG 2.1 A/AA, colour contrast included) in real Chromium.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir]
//        AISEP_AXE=<path to axe.min.js> node dashboard-smoke.cjs
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const base = process.env.AISEP_URL || 'http://localhost:8080';
const shots = process.env.AISEP_SHOTS || '.';
const token = fs.readFileSync(process.env.AISEP_BOOTSTRAP_TOKEN_FILE, 'utf8').trim();
const adminPw = 'Smoke-' + crypto.randomBytes(9).toString('hex');
const userPw = 'User-' + crypto.randomBytes(9).toString('hex');

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

// axe-core is injected as a script; the test browser context bypasses the app's strict CSP for that only.
const axePath = process.env.AISEP_AXE;

async function axeCheck(page, label) {
  await page.addScriptTag({ path: axePath });
  const result = await page.evaluate(async () => {
    const r = await window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } });
    return { violations: r.violations.map((v) => ({ id: v.id, impact: v.impact, nodes: v.nodes.map((n) => n.target.join(' ')).slice(0, 5) })),
      passes: r.passes.length };
  });
  console.log('AXE', label, 'violations', result.violations.length, 'passed rules', result.passes, JSON.stringify(result.violations));
  if (result.violations.length) throw new Error('Accessibility violations on ' + label);
}

(async () => {
  const browser = await chromium.launch();
  const admin = await (await browser.newContext({ bypassCSP: true })).newPage();
  const step = (m) => console.log('STEP', m);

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
  step('admin signed in');

  // Administration dashboard.
  await admin.getByRole('link', { name: 'Dashboard' }).click();
  await admin.getByRole('heading', { name: 'Administration dashboard' }).waitFor();
  await admin.getByRole('heading', { name: 'Users', exact: true }).waitFor();
  const indicators = await admin.locator('main section h2').allTextContents();
  console.log('INDICATORS', indicators.length, indicators.join(' | '));
  if (indicators.length !== 12) throw new Error('expected 12 indicators');
  await admin.screenshot({ path: `${shots}/m17-01-admin-dashboard.png`, fullPage: true });
  await axeCheck(admin, 'admin dashboard');

  // A user, created by the administrator.
  await admin.getByRole('link', { name: 'Users', exact: true }).click();
  await admin.getByRole('button', { name: 'New user' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByLabel('Username').fill('nina');
  await dialog.getByLabel('E-mail', { exact: true }).fill('nina@example.test');
  await dialog.getByLabel('Display name').fill('Nina Owner');
  await dialog.getByRole('button', { name: 'Create user' }).click();
  const temp = (await dialog.getByLabel('Temporary password', { exact: true }).textContent()).trim();
  await dialog.getByRole('button', { name: 'Done' }).click();
  await admin.getByRole('link', { name: 'nina' }).waitFor();

  const user = await (await browser.newContext({ bypassCSP: true })).newPage();
  await user.goto(base + '/login');
  await user.getByLabel('Username or e-mail').fill('nina');
  await user.getByLabel('Password').fill(temp);
  await user.getByRole('button', { name: 'Sign in' }).click();
  await user.getByRole('heading', { name: 'Change your password' }).waitFor();
  await user.getByLabel('Current password').fill(temp);
  await user.getByLabel('New password', { exact: true }).fill(userPw);
  await user.getByLabel('Repeat new password').fill(userPw);
  await user.getByRole('button', { name: 'Change password' }).click();
  await user.getByRole('heading', { name: 'Welcome, Nina Owner' }).waitFor();
  step('user signed in');

  // The user creates a project, so the dashboard has content.
  const created = await user.evaluate(async () => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch('/api/v1/projects', { method: 'POST', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf) },
      body: JSON.stringify({ name: 'Coffee shop', autonomyMode: 'APPROVAL_BASED', repositoryMode: 'LOCAL' }) });
    return r.status;
  });
  if (created !== 201) throw new Error('project ' + created);
  await user.reload();
  const region = user.getByRole('region', { name: 'My dashboard' });
  await region.getByRole('link', { name: /Coffee shop/ }).waitFor();
  const panelTitles = await region.locator('h2').allTextContents();
  console.log('PANELS', panelTitles.length, panelTitles.join(' | '));
  if (panelTitles.length !== 10) throw new Error('expected 10 panels');
  await user.screenshot({ path: `${shots}/m17-02-user-dashboard.png`, fullPage: true });
  await axeCheck(user, 'user dashboard');

  // Live notification: the administrator grants a capability; the user's bell updates without a reload.
  await user.getByRole('button', { name: 'Notifications', exact: true }).waitFor();
  await admin.getByRole('link', { name: 'nina' }).click();
  await admin.getByRole('heading', { name: /Nina Owner/ }).waitFor();
  await admin.getByLabel('Tester (TESTER_ACCESS)').click();
  const reason = admin.getByLabel(/Reason/);
  if (await reason.count()) await reason.fill('Joins QA');
  const grant = admin.getByRole('button', { name: 'Grant' });
  if (await grant.count()) await grant.click();
  const started = Date.now();
  await user.getByRole('button', { name: 'Notifications, 1 unread' }).waitFor({ timeout: 15000 });
  console.log('LIVE BELL UPDATE AFTER', Date.now() - started, 'ms');
  await user.getByRole('button', { name: 'Notifications, 1 unread' }).click();
  const pop = user.getByRole('dialog', { name: 'Notifications' });
  await pop.getByText('Capability granted: tester').waitFor();
  await user.waitForTimeout(600); // let the popover's opening transition finish before measuring contrast
  await user.screenshot({ path: `${shots}/m17-03-notification-centre.png` });
  await axeCheck(user, 'notification centre');
  await pop.getByText('Capability granted: tester').click();
  await user.getByRole('button', { name: 'Notifications', exact: true }).waitFor();
  step('notification read');

  // Notification settings page.
  await user.goto(base + '/notifications');
  await user.getByRole('heading', { name: 'E-mail notifications' }).waitFor();
  await user.getByRole('list', { name: 'Notifications' }).getByText('Capability granted: tester').waitFor();
  console.log('SMTP NOTE', await user.getByText(/E-mail is not configured on this server/).count());
  await user.screenshot({ path: `${shots}/m17-04-notifications-page.png`, fullPage: true });
  await axeCheck(user, 'notifications page');

  // A user is refused the administration dashboard.
  const refused = await user.evaluate(async () => (await fetch('/api/v1/dashboard/admin', { credentials: 'same-origin' })).status);
  console.log('USER GET /dashboard/admin', refused);
  if (refused !== 403) throw new Error('expected 403');
  await browser.close();
  console.log('DONE');
})().catch((e) => { console.error('FAILED', e); process.exit(1); });
