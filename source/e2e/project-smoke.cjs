// Browser smoke test of M3 projects against a running AI-SEP on a fresh database:
// first admin (setup + MFA) -> creates user Vera -> creates a project -> adds Vera as Viewer ->
// Vera sees the project with only Viewer sections and cannot edit -> a project Vera is not in is
// hidden (404) -> Owner archives the project -> admin restores it.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node project-smoke.cjs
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

(async () => {
  const browser = await chromium.launch();
  const admin = await (await browser.newContext()).newPage();
  const step = (who, m) => console.log('STEP', who, m, '->', who === 'admin' ? admin.url() : user.url());
  let user;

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

  // A second user, created through the admin API with the admin's session
  await admin.getByRole('link', { name: 'Users' }).click();
  await admin.getByRole('button', { name: 'New user' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByLabel('Username').fill('vera');
  await dialog.getByLabel('E-mail', { exact: true }).fill('vera@example.test');
  await dialog.getByLabel('Display name').fill('Vera Viewer');
  await dialog.getByRole('button', { name: 'Create user' }).click();
  const temp = (await dialog.getByLabel('Temporary password', { exact: true }).textContent()).trim();
  await dialog.getByRole('button', { name: 'Done' }).click();

  // Admin creates two projects
  await admin.getByRole('link', { name: 'Projects' }).click();
  for (const name of ['Web shop', 'Secret project']) {
    await admin.getByRole('button', { name: 'New project' }).click();
    await admin.getByRole('dialog').getByLabel('Name').fill(name);
    await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
    await admin.getByRole('heading', { name: new RegExp(name) }).waitFor();
    if (name === 'Web shop') {
      await admin.screenshot({ path: `${shots}/m3-01-workspace-owner.png` });
      await admin.getByRole('link', { name: 'Members' }).click();
      await admin.getByLabel('Add a person').fill('ver');
      await admin.getByText('Vera Viewer (vera)').click();
      await admin.getByLabel('Role', { exact: true }).click();
      await admin.getByRole('option', { name: 'Viewer' }).click();
      await admin.getByRole('button', { name: 'Add' }).click();
      await admin.getByRole('table', { name: 'Members' }).getByText(/Vera Viewer/).waitFor();
      await admin.screenshot({ path: `${shots}/m3-02-members.png` });
    }
    await admin.getByRole('link', { name: 'Projects' }).first().click();
  }
  const secretId = await admin.evaluate(async () => {
    const r = await fetch('/api/v1/projects?q=Secret', { credentials: 'same-origin' });
    return (await r.json()).items[0].id;
  });
  step('admin', 'two projects created');

  // Vera signs in and sees only the Web shop, as a Viewer
  user = await (await browser.newContext()).newPage();
  await user.goto(base + '/login');
  await user.getByLabel('Username or e-mail').fill('vera');
  await user.getByLabel('Password').fill(temp);
  await user.getByRole('button', { name: 'Sign in' }).click();
  await user.getByLabel('Current password').fill(temp);
  await user.getByLabel('New password', { exact: true }).fill(userPw);
  await user.getByLabel('Repeat new password').fill(userPw);
  await user.getByRole('button', { name: 'Change password' }).click();
  await user.getByRole('link', { name: 'Projects' }).click();
  const table = user.getByRole('table', { name: 'Projects' });
  await table.waitFor();
  console.log('VERA SEES PROJECTS', (await table.locator('tbody tr').allTextContents()).join(' | '));
  await table.getByRole('link', { name: 'Web shop' }).click();
  const nav = user.getByRole('navigation', { name: 'Project sections' });
  await nav.waitFor();
  console.log('VERA SECTIONS', (await nav.locator('a').allTextContents()).join(', '));
  console.log('VERA NAME FIELD DISABLED', await user.getByLabel('Name').isDisabled());
  console.log('VERA ARCHIVE BUTTONS', await user.getByRole('button', { name: 'Archive' }).count());
  await user.screenshot({ path: `${shots}/m3-03-workspace-viewer.png` });
  const idor = await user.request.get(`${base}/api/v1/projects/${secretId}`);
  const idorMembers = await user.request.get(`${base}/api/v1/projects/${secretId}/members`);
  console.log('VERA GET OTHER PROJECT', idor.status(), 'MEMBERS', idorMembers.status());
  const patch = await user.evaluate(async (id) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(`/api/v1/projects/${id}`, { method: 'PATCH', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf), 'If-Match': '"0"' },
      body: JSON.stringify({ name: 'Hijacked' }) });
    return r.status;
  }, await user.evaluate(() => location.pathname.split('/')[2]));
  console.log('VERA PATCH AS VIEWER', patch);

  // Owner (the admin created it, so the admin is Owner) archives; admin restores
  await admin.getByRole('link', { name: 'Web shop' }).click();
  await admin.getByRole('button', { name: 'Archive' }).click();
  await admin.getByText('Archived').first().waitFor();
  await admin.getByRole('button', { name: 'Restore' }).click();
  await admin.getByRole('button', { name: 'Archive' }).waitFor();
  step('admin', 'archived and restored');
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
