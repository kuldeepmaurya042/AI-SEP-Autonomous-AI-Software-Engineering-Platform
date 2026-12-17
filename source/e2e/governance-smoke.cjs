// Browser smoke test of M4 governance against a running AI-SEP on a fresh database:
// first admin (setup + MFA) -> creates user Olga -> Olga creates a project, reads the disclosure and
// requests cloud AI for requirements & documents -> the admin reviews the same disclosure version and
// approves -> Olga sees the scope approved and AI available -> the admin revokes it -> Olga archives
// the project -> the admin deletes it permanently (destructive authorization requested, approved, used).
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node governance-smoke.cjs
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
  await admin.getByRole('button', { name: 'New user' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByLabel('Username').fill('olga');
  await dialog.getByLabel('E-mail', { exact: true }).fill('olga@example.test');
  await dialog.getByLabel('Display name').fill('Olga Owner');
  await dialog.getByRole('button', { name: 'Create user' }).click();
  const temp = (await dialog.getByLabel('Temporary password', { exact: true }).textContent()).trim();
  await dialog.getByRole('button', { name: 'Done' }).click();

  user = await (await browser.newContext()).newPage();
  await user.goto(base + '/login');
  await user.getByLabel('Username or e-mail').fill('olga');
  await user.getByLabel('Password').fill(temp);
  await user.getByRole('button', { name: 'Sign in' }).click();
  await user.getByLabel('Current password').fill(temp);
  await user.getByLabel('New password', { exact: true }).fill(userPw);
  await user.getByLabel('Repeat new password').fill(userPw);
  await user.getByRole('button', { name: 'Change password' }).click();
  await user.getByRole('link', { name: 'Projects' }).click();
  await user.getByRole('button', { name: 'New project' }).click();
  await user.getByRole('dialog').getByLabel('Name').fill('Claims portal');
  await user.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
  await user.getByText('AI actions are unavailable').waitFor();
  console.log('AI BEFORE', (await user.getByText('AI actions are unavailable').textContent()).trim());
  await user.getByRole('link', { name: 'Cloud AI' }).click();
  await user.getByRole('button', { name: 'Request' }).first().click();
  const disclosure = (await user.getByLabel('Disclosure', { exact: true }).textContent());
  console.log('DISCLOSURE MENTIONS', ['Anthropic', '30 days', 'Risks', 'Revocation'].filter((w) => disclosure.includes(w)).join(','));
  await user.getByLabel('I have read this disclosure').check();
  await user.screenshot({ path: `${shots}/m4-01-disclosure.png` });
  await user.getByRole('button', { name: 'Send request' }).click();
  await user.getByText('Requested — waiting for an administrator').waitFor();
  step('user', 'opt-in requested');

  await admin.getByRole('link', { name: 'Governance' }).click();
  await admin.getByRole('button', { name: 'Review' }).click();
  await admin.getByLabel('Disclosure', { exact: true }).waitFor();
  await admin.screenshot({ path: `${shots}/m4-02-admin-review.png` });
  await admin.getByRole('button', { name: 'Approve' }).click();
  await admin.getByRole('cell', { name: 'APPROVED' }).waitFor();
  step('admin', 'opt-in approved');

  await user.reload();
  await user.getByText('Approved', { exact: true }).waitFor();
  await user.getByRole('link', { name: 'Overview' }).click();
  await user.waitForTimeout(500);
  console.log('AI AFTER APPROVAL UNAVAILABLE NOTICE', await user.getByText('AI actions are unavailable').count());
  await user.screenshot({ path: `${shots}/m4-03-approved.png` });

  await admin.getByRole('button', { name: 'Revoke' }).click();
  await admin.getByLabel('Reason (required)').fill('Contract under review');
  await admin.getByRole('dialog').getByRole('button', { name: 'Revoke' }).click();
  await admin.getByRole('cell', { name: 'REVOKED' }).waitFor();
  await user.reload();
  await user.getByText('AI actions are unavailable').waitFor();
  console.log('AI AFTER REVOKE', (await user.getByText('AI actions are unavailable').textContent()).trim());

  await user.getByRole('button', { name: 'Archive' }).click();
  await user.getByText('Archived').first().waitFor();
  const projectPath = new URL(user.url()).pathname.split('/').slice(0, 3).join('/');
  const noAuth = await admin.evaluate(async (path) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    return (await fetch('/api/v1' + path, { method: 'DELETE', credentials: 'same-origin', headers: { 'X-XSRF-TOKEN': decodeURIComponent(csrf) } })).status;
  }, projectPath);
  console.log('ADMIN DELETE WITHOUT AUTHORIZATION', noAuth);
  await admin.goto(base + projectPath);
  await admin.getByRole('button', { name: 'Delete permanently' }).click();
  await admin.getByLabel('Reason (recorded)').fill('Customer requested deletion');
  await admin.getByLabel('Project key').fill(await admin.evaluate(() => document.querySelector('h1 span')?.textContent ?? ''));
  await admin.getByRole('dialog').getByRole('button', { name: 'Delete' }).click();
  await admin.getByRole('heading', { name: 'Projects' }).waitFor();
  const gone = await user.request.get(base + '/api/v1' + projectPath);
  console.log('PROJECT AFTER DELETE', gone.status());
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
