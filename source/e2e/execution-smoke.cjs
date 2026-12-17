// Browser smoke test of M5 execution administration against a running AI-SEP connected to an
// execution host over mutual TLS: first admin (setup + MFA) -> Execution page shows the host
// reachable -> registers the base and egress-proxy images by digest -> unknown image refused ->
// saves a dependency allowlist (invalid host refused).
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node execution-smoke.cjs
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



  await admin.getByRole('link', { name: 'Execution' }).click();
  await admin.getByText(/Execution host reachable/).waitFor();
  console.log('STATUS', (await admin.getByText(/Execution host/).textContent()).trim());
  for (const [name, ref, purpose] of [['shell', 'aisep/base:noble', 'BUILD'], ['egress-proxy', 'aisep/egress-proxy:1', 'PROXY']]) {
    await admin.getByLabel('Name', { exact: true }).fill(name);
    await admin.getByLabel('Image reference').fill(ref);
    await admin.getByLabel('Purpose').click();
    await admin.getByRole('option', { name: purpose, exact: true }).click();
    await admin.getByRole('button', { name: 'Register' }).click();
    await admin.getByRole('cell', { name: ref }).waitFor();
  }
  console.log('IMAGES', (await admin.getByRole('table', { name: 'Sandbox images' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.getByLabel('Name', { exact: true }).fill('ghost');
  await admin.getByLabel('Image reference').fill('aisep/ghost:9');
  await admin.getByRole('button', { name: 'Register' }).click();
  console.log('UNKNOWN IMAGE', (await admin.getByRole('alert').filter({ hasText: 'no image' }).textContent()).trim());
  await admin.getByLabel('One host per line').fill('repo.maven.apache.org\nnot a host');
  await admin.getByRole('button', { name: 'Save' }).click();
  console.log('INVALID HOST', (await admin.getByRole('alert').filter({ hasText: 'Not a host' }).textContent()).trim());
  await admin.getByLabel('One host per line').fill('repo.maven.apache.org\n.npmjs.org');
  await admin.getByRole('button', { name: 'Save' }).click();
  await admin.waitForTimeout(800);
  await admin.reload();
  await admin.getByText(/proxy registered/).waitFor();
  console.log('ALLOWLIST', (await admin.getByLabel('One host per line').inputValue()).replace(/\n/g, ','));
  await admin.screenshot({ path: `${shots}/m5-01-execution.png`, fullPage: true });
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
