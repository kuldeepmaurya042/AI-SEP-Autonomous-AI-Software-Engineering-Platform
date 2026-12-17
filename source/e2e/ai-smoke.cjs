// Browser smoke test of M7 AI administration against a running AI-SEP whose provider endpoint is a
// local simulator of the Anthropic Models API (no real key is available): first admin (setup + MFA)
// -> AI page reports the provider configured -> checks a model with the provider and approves it ->
// an unknown model is reported -> adds a price -> gives the Architect a new definition version with
// the model -> sets a monthly budget -> usage tab is empty.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node ai-smoke.cjs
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

  await admin.getByRole('link', { name: 'AI', exact: true }).click();
  await admin.getByText(/Provider anthropic configured/).waitFor();
  console.log('STATUS', (await admin.getByText(/Provider anthropic configured/).textContent()).trim());
  await admin.getByLabel('Model identifier').fill('ghost-model');
  await admin.getByRole('button', { name: 'Check with provider' }).click();
  console.log('UNKNOWN', (await admin.getByText('The provider does not know this model.').textContent()).trim());
  await admin.getByLabel('Model identifier').fill('vendor-model-9');
  await admin.getByRole('button', { name: 'Check with provider' }).click();
  console.log('CHECK', (await admin.getByText(/context 300000 tokens/).textContent()).trim());
  await admin.getByRole('button', { name: 'Approve', exact: true }).click();
  await admin.getByRole('cell', { name: 'vendor-model-9', exact: true }).waitFor();
  console.log('MODELS', (await admin.getByRole('table', { name: 'Approved models' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m7-01-models.png`, fullPage: true });

  await admin.getByRole('tab', { name: 'Prices' }).click();
  await admin.getByLabel('Model', { exact: true }).click();
  await admin.getByRole('option', { name: 'vendor-model-9' }).click();
  await admin.getByLabel('Input', { exact: true }).fill('3');
  await admin.getByLabel('Output', { exact: true }).fill('15');
  await admin.getByLabel('Cache write').fill('3.75');
  await admin.getByLabel('Cache read').fill('0.3');
  await admin.getByRole('button', { name: 'Add price' }).click();
  await admin.getByRole('cell', { name: '15 USD', exact: true }).waitFor();
  console.log('PRICES', (await admin.getByRole('table', { name: 'Prices' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m7-02-prices.png`, fullPage: true });

  await admin.getByRole('tab', { name: 'Agents' }).click();
  await admin.getByRole('button', { name: 'Versions of Architect' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByRole('button', { name: 'New version' }).click();
  await dialog.getByLabel('Model').click();
  await admin.getByRole('option', { name: 'vendor-model-9' }).click();
  await dialog.getByLabel('Max output tokens').fill('8000');
  await dialog.getByLabel('Notes').fill('Assign the approved model');
  await admin.screenshot({ path: `${shots}/m7-03-new-version.png`, fullPage: true });
  await dialog.getByRole('button', { name: 'Save version' }).click();
  await dialog.getByText('v2 (active)').waitFor();
  console.log('VERSIONS', (await dialog.getByRole('table', { name: 'Versions' }).locator('tbody tr').allTextContents()).join(' | '));
  await dialog.getByRole('button', { name: 'Close' }).click();
  console.log('AGENTS', (await admin.getByRole('table', { name: 'Agent definitions' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m7-04-agents.png`, fullPage: true });

  await admin.getByRole('tab', { name: 'Budgets' }).click();
  await admin.getByLabel('User', { exact: true }).fill('admin');
  await admin.getByRole('option', { name: /Smoke Admin/ }).click();
  await admin.getByLabel('Monthly limit (USD)').fill('25');
  await admin.getByRole('button', { name: 'Save budget' }).click();
  await admin.getByRole('cell', { name: '25 USD', exact: true }).waitFor();
  console.log('BUDGETS', (await admin.getByRole('table', { name: 'Budgets' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m7-05-budgets.png`, fullPage: true });

  await admin.getByRole('tab', { name: 'Usage' }).click();
  console.log('USAGE', (await admin.getByText('No AI usage in this period.').textContent()).trim());
  const exportResp = await admin.request.get(base + '/api/v1/admin/ai/usage/export');
  console.log('EXPORT', exportResp.status(), exportResp.headers()['content-type'], (await exportResp.text()).split('\r\n')[0]);
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
