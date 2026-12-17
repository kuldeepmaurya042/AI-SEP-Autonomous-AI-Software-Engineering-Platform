// Browser smoke test of M2 user administration against a running AI-SEP on a fresh database:
// first admin (setup + MFA) -> create a user with the Tester capability -> that user signs in with
// the temporary password, changes it and sees the capability -> admin revokes it with a reason ->
// the user no longer sees it -> admin deactivates the user -> the user's session ends -> the last
// admin cannot deactivate themselves.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node admin-smoke.cjs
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
  await admin.getByRole('link', { name: 'Users' }).click();
  await admin.getByRole('table', { name: 'Users' }).waitFor();
  step('admin', 'users list');

  await admin.getByRole('button', { name: 'New user' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByLabel('Username').fill('tess');
  await dialog.getByLabel('E-mail', { exact: true }).fill('tess@example.test');
  await dialog.getByLabel('Display name').fill('Tess Tester');
  await dialog.getByLabel('Tester (TESTER_ACCESS)').check();
  await dialog.getByRole('button', { name: 'Create user' }).click();
  const temp = (await dialog.getByLabel('Temporary password', { exact: true }).textContent()).trim();
  await admin.screenshot({ path: `${shots}/m2-01-created.png` });
  console.log('TEMP PASSWORD LENGTH', temp.length);
  await dialog.getByRole('button', { name: 'Done' }).click();
  await admin.getByRole('link', { name: 'tess' }).waitFor();
  await admin.screenshot({ path: `${shots}/m2-02-users.png` });

  user = await (await browser.newContext()).newPage();
  await user.goto(base + '/login');
  await user.getByLabel('Username or e-mail').fill('tess');
  await user.getByLabel('Password').fill(temp);
  await user.getByRole('button', { name: 'Sign in' }).click();
  await user.getByRole('heading', { name: 'Change your password' }).waitFor();
  step('user', 'forced password change');
  await user.getByLabel('Current password').fill(temp);
  await user.getByLabel('New password', { exact: true }).fill(userPw);
  await user.getByLabel('Repeat new password').fill(userPw);
  await user.getByRole('button', { name: 'Change password' }).click();
  await user.getByRole('heading', { name: 'Welcome, Tess Tester' }).waitFor();
  await user.getByLabel('Your capabilities').getByText('Tester').waitFor();
  console.log('USER SEES CAPABILITY', true);
  console.log('USER HAS ADMIN MENU', await user.getByRole('link', { name: 'Users' }).count());
  const adminApi = await user.request.get(base + '/api/v1/admin/users');
  console.log('USER GET /admin/users', adminApi.status());

  await admin.getByRole('link', { name: 'tess' }).click();
  await admin.getByRole('heading', { name: /Tess Tester/ }).waitFor();
  await admin.getByLabel('Tester (TESTER_ACCESS)').click();
  await admin.getByLabel(/Reason/).fill('Smoke test revocation');
  await admin.getByRole('button', { name: 'Revoke' }).click();
  await admin.waitForTimeout(500);
  await admin.screenshot({ path: `${shots}/m2-03-detail.png`, fullPage: true });
  await user.reload();
  await user.getByText('None yet.').waitFor();
  console.log('CAPABILITY GONE FOR USER', true);

  await admin.getByRole('button', { name: 'Deactivate' }).click();
  await admin.getByRole('button', { name: 'Confirm' }).click();
  await admin.getByText('Status: Deactivated').waitFor();
  const me = await user.request.get(base + '/api/v1/auth/me');
  console.log('USER /auth/me AFTER DEACTIVATION', me.status());
  await user.reload();
  await user.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  step('user', 'sent to sign-in');

  await admin.getByRole('link', { name: 'Users' }).click();
  await admin.getByRole('link', { name: 'admin', exact: true }).click();
  await admin.getByRole('button', { name: 'Deactivate' }).click();
  await admin.getByRole('button', { name: 'Confirm' }).click();
  console.log('SELF-DEACTIVATION', (await admin.getByRole('alert').first().textContent()).trim());
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
