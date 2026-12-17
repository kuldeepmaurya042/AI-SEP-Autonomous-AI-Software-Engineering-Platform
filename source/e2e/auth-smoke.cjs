// Browser smoke test of the M1 sign-in flow against a running AI-SEP on a fresh database:
// first-run setup -> failed sign-in -> sign-in -> forced MFA enrolment -> recovery codes -> home
// -> sign out -> sign in -> MFA with a recovery code. Needs Playwright (pre-installed or npm i playwright).
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node auth-smoke.cjs
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const base = process.env.AISEP_URL || 'http://localhost:8080';
const token = fs.readFileSync(process.env.AISEP_BOOTSTRAP_TOKEN_FILE, 'utf8').trim();
const pw = 'Smoke-' + crypto.randomBytes(9).toString('hex');

function b32(s) { const a='ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits='';
  for (const c of s.replace(/=+$/,'')) bits += a.indexOf(c).toString(2).padStart(5,'0');
  const out=[]; for (let i=0;i+8<=bits.length;i+=8) out.push(parseInt(bits.slice(i,i+8),2)); return Buffer.from(out); }
function totp(secret, offset = 0) { const step = Math.floor(Date.now()/30000) + offset; const msg = Buffer.alloc(8);
  msg.writeBigUInt64BE(BigInt(step)); const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest();
  const o = h[h.length-1] & 15; return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6,'0'); }

(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage();
  const shot = async (n) => page.screenshot({ path: `${process.env.AISEP_SHOTS || '.'}/${n}.png` });
  const step = (m) => console.log('STEP', m, '->', page.url());

  await page.goto(base + '/');
  await page.getByRole('heading', { name: 'Create the first administrator' }).waitFor();
  step('redirected to setup'); await shot('01-setup');
  await page.getByLabel('Setup token').fill(token);
  await page.getByLabel('Username').fill('admin');
  await page.getByLabel('E-mail').fill('admin@example.test');
  await page.getByLabel('Display name').fill('Smoke Admin');
  await page.getByLabel('Password').fill(pw);
  await page.getByRole('button', { name: 'Create administrator' }).click();
  await page.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor();
  step('admin created, on sign-in'); await shot('02-login');

  // wrong password first
  await page.getByLabel('Username or e-mail').fill('admin');
  await page.getByLabel('Password').fill('not-the-password');
  await page.getByRole('button', { name: 'Sign in' }).click();
  console.log('ALERT', await page.getByRole('alert').textContent());

  await page.getByLabel('Password').fill(pw);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await page.waitForURL(/mfa|\/$/);
  step('after sign-in');
  if (page.url().includes('/mfa/enrol')) {
    await page.getByText('Or enter this key manually').waitFor(); await shot('03-enrol');
    const secret = (await page.locator('code').textContent()).trim();
    await page.getByLabel('6-digit code').fill(totp(secret));
    await page.getByRole('button', { name: 'Turn on' }).click();
    await page.getByRole('list', { name: 'Recovery codes' }).waitFor(); await shot('04-recovery');
    const codes = await page.getByRole('list', { name: 'Recovery codes' }).locator('li').allTextContents();
    console.log('RECOVERY CODES', codes.length);
    await page.getByRole('button', { name: 'I have saved them' }).click();
    await page.getByRole('heading', { name: /Welcome, Smoke Admin/ }).waitFor();
    step('home'); await shot('05-home');

    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('heading', { name: 'Sign in to AI-SEP' }).waitFor(); step('signed out');
    const r = await page.request.get(base + '/api/v1/auth/me'); console.log('ME AFTER LOGOUT', r.status());

    await page.getByLabel('Username or e-mail').fill('admin');
    await page.getByLabel('Password').fill(pw);
    await page.getByRole('button', { name: 'Sign in' }).click();
    await page.getByRole('heading', { name: 'Two-step verification' }).waitFor(); step('mfa verify'); await shot('06-verify');
    // the enrolment code's step is spent (replay protection), so use the next window if needed
    await page.getByLabel('Verification code').fill(codes[0]);
    await page.getByRole('button', { name: 'Verify' }).click();
    await page.getByRole('heading', { name: /Welcome, Smoke Admin/ }).waitFor(); step('home via recovery code');
    const cookies = await page.context().cookies();
    console.log('COOKIES', cookies.map(c => `${c.name} httpOnly=${c.httpOnly} sameSite=${c.sameSite}`).join('; '));
  }
  await browser.close();
})().catch(e => { console.error('FAILED', e.message); process.exit(1); });
