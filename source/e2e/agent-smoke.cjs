// Browser smoke test of M8 agent runtime against a running AI-SEP whose provider endpoint is a local
// simulator of the Anthropic API (no real key is available): first admin (setup + MFA) -> approves a
// model with a price and gives the Requirements Analyst a definition version with it -> creates a
// project and gets its cloud-AI opt-in approved -> starts a Requirements Analyst session from the
// Activity section -> live output arrives over SSE -> the session completes and its conversation is
// shown with model output rendered without raw HTML.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node agent-smoke.cjs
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

  const call = (method, url, body) => admin.evaluate(async ([m, u, b]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf) }, body: b ? JSON.stringify(b) : undefined });
    return { status: r.status, body: await r.json().catch(() => null) };
  }, [method, url, body]);

  // Model, price and the analyst's definition through the AI page
  await admin.getByRole('link', { name: 'AI', exact: true }).click();
  await admin.getByLabel('Model identifier').fill('vendor-model-9');
  await admin.getByRole('button', { name: 'Approve', exact: true }).click();
  await admin.getByRole('cell', { name: 'vendor-model-9', exact: true }).waitFor();
  const price = await call('POST', '/api/v1/admin/ai/prices', { modelId: 'vendor-model-9', inputPerMtok: 3, outputPerMtok: 15, cacheWritePerMtok: 3.75, cacheReadPerMtok: 0.3 });
  console.log('PRICE', price.status);
  await admin.getByRole('tab', { name: 'Agents' }).click();
  await admin.getByRole('button', { name: 'Versions of Requirements Analyst' }).click();
  const defDialog = admin.getByRole('dialog');
  await defDialog.getByRole('button', { name: 'New version' }).click();
  await defDialog.getByLabel('Model').click();
  await admin.getByRole('option', { name: 'vendor-model-9' }).click();
  await defDialog.getByLabel('Max output tokens').fill('4000');
  await defDialog.getByRole('button', { name: 'Save version' }).click();
  await defDialog.getByText('v2 (active)').waitFor();
  await defDialog.getByRole('button', { name: 'Close' }).click();

  // Project with an approved opt-in for requirements and documents
  await admin.getByRole('link', { name: 'Projects' }).click();
  await admin.getByRole('button', { name: 'New project' }).click();
  await admin.getByRole('dialog').getByLabel('Name').fill('Loyalty app');
  await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
  await admin.getByRole('heading', { name: /Loyalty app/ }).waitFor();
  const projectId = admin.url().split('/projects/')[1].split('/')[0];
  const disclosure = (await call('GET', `/api/v1/projects/${projectId}/optins`)).body.currentDisclosure.version;
  const req = await call('POST', `/api/v1/projects/${projectId}/optins/REQ_DOCS/request`, { disclosureVersion: disclosure });
  const optInId = req.body.optInId;
  const approved = await call('POST', `/api/v1/admin/optin-requests/${optInId}/approve`, { disclosureVersion: disclosure });
  console.log('OPT-IN', req.status, approved.status);
  await admin.reload();

  // Start the Requirements Analyst from the Activity section and watch it live
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Activity' }).click();
  await admin.getByText('Live', { exact: true }).waitFor();
  await admin.getByRole('button', { name: 'Start agent' }).click();
  await admin.getByRole('dialog').getByLabel('Task').fill('Extract the requirements from the uploaded documents.');
  await admin.screenshot({ path: `${shots}/m8-01-start.png`, fullPage: true });
  await admin.getByRole('dialog').getByRole('button', { name: 'Start' }).click();
  const liveCell = admin.locator('[data-testid^="live-"]');
  await liveCell.waitFor({ timeout: 15000 });
  console.log('LIVE', (await liveCell.textContent()).trim());
  await admin.screenshot({ path: `${shots}/m8-02-live.png`, fullPage: true });
  await admin.getByText('Completed', { exact: true }).waitFor({ timeout: 20000 });
  console.log('SESSIONS', (await admin.getByRole('table', { name: 'Agent sessions' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.getByRole('button', { name: /Extract the requirements/ }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByText('No requirement documents').waitFor();
  console.log('DIALOG', (await dialog.getByText(/Definition v/).textContent()).trim());
  console.log('SCRIPT TAGS IN DIALOG', await dialog.locator('script').count(), '| BOLD', await dialog.locator('strong', { hasText: 'No requirement documents' }).count());
  await admin.screenshot({ path: `${shots}/m8-03-session.png`, fullPage: true });
  const sessions = (await call('GET', `/api/v1/projects/${projectId}/agent-sessions`)).body;
  const usage = (await call('GET', '/api/v1/admin/ai/usage?groupBy=agent')).body;
  console.log('USAGE', JSON.stringify(usage.map((u) => [u.key, u.calls, u.inputTokens, u.outputTokens, u.cost])));
  console.log('SESSION', sessions[0].status, sessions[0].stepCount, sessions[0].modelId);
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
