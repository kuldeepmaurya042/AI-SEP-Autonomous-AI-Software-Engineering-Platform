// Browser smoke test of M6 document intake against a running AI-SEP connected to an execution host
// over mutual TLS, without a ClamAV daemon: first admin (setup + MFA) -> sees uploads refused until
// unscanned files are accepted -> registers the parse image -> creates a project -> uploads a PDF
// with a scanned page -> it is parsed in the sandbox (text + OCR with page references) -> writes
// Markdown requirements -> downloads the original and checks its SHA-256 -> renamed file refused.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token AISEP_FIXTURES=<src/test/resources/intake>
//        [AISEP_URL=...] [AISEP_SHOTS=dir] node intake-smoke.cjs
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
  const fixtures = process.env.AISEP_FIXTURES;
  // Execution page: scanner panel, then register the parse image
  await admin.getByRole('link', { name: 'Execution' }).click();
  await admin.getByText(/Uploads are refused until you accept unscanned files/).waitFor();
  console.log('SCANNER', (await admin.getByText(/No malware scanner is configured/).textContent()).trim());
  await admin.getByRole('button', { name: 'Accept unscanned uploads' }).click();
  await admin.getByText(/Uploads are accepted and marked/).waitFor();
  await admin.getByLabel('Name', { exact: true }).fill('parse');
  await admin.getByLabel('Image reference').fill('aisep/parse:1');
  await admin.getByLabel('Purpose').click();
  await admin.getByRole('option', { name: 'TOOL', exact: true }).click();
  await admin.getByRole('button', { name: 'Register' }).click();
  await admin.getByRole('cell', { name: 'aisep/parse:1' }).waitFor();
  await admin.screenshot({ path: `${shots}/m6-01-scanner-and-parse-image.png`, fullPage: true });
  step('admin', 'scanner acknowledged, parse image registered');

  // Project and Documents section
  await admin.getByRole('link', { name: 'Projects' }).click();
  await admin.getByRole('button', { name: 'New project' }).click();
  await admin.getByRole('dialog').getByLabel('Name').fill('Invoicing');
  await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
  await admin.getByRole('heading', { name: /Invoicing/ }).waitFor();
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Documents' }).click();
  await admin.getByText('No documents yet.').waitFor();

  await admin.getByLabel('Document file').setInputFiles(`${fixtures}/requirements.pdf`);
  await admin.getByRole('cell', { name: 'requirements.pdf', exact: true }).waitFor();
  await admin.getByText('Parsed', { exact: true }).waitFor({ timeout: 180000 });
  console.log('ROW', (await admin.getByRole('table', { name: 'Documents' }).locator('tbody tr').first().textContent()).trim());
  await admin.screenshot({ path: `${shots}/m6-02-documents.png`, fullPage: true });

  await admin.getByRole('button', { name: 'requirements.pdf', exact: true }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByText(/SCANNED REQUIREMENT REQ-9/).waitFor();
  console.log('OCR', (await dialog.getByText(/OCR confidence/).first().textContent()).trim(), '| refs',
    (await dialog.getByText(/^page \d$/).allTextContents()).join(','));
  await admin.screenshot({ path: `${shots}/m6-03-extracted.png`, fullPage: true });
  const href = await dialog.getByRole('link', { name: 'Download' }).getAttribute('href');
  const download = await admin.request.get(base + href);
  const sha = crypto.createHash('sha256').update(await download.body()).digest('hex');
  const expected = crypto.createHash('sha256').update(fs.readFileSync(`${fixtures}/requirements.pdf`)).digest('hex');
  console.log('DOWNLOAD', download.status(), download.headers()['content-disposition'], 'nosniff=' + download.headers()['x-content-type-options'],
    'sha256 matches=' + (sha === expected));
  await dialog.getByRole('button', { name: 'Close' }).click();

  // Typed Markdown requirements with a safe preview
  await admin.getByRole('button', { name: 'Write requirements' }).click();
  const editor = admin.getByRole('dialog');
  await editor.getByLabel(/Title/).fill('Scope');
  await editor.getByLabel('Markdown').fill('# Scope\n\n- REQ-50 Invoices are numbered\n\n<script>alert(1)</script>');
  await editor.getByRole('tab', { name: 'Preview' }).click();
  console.log('PREVIEW h1=' + await editor.locator('[data-testid=markdown-preview] h1').count(),
    'script=' + await editor.locator('[data-testid=markdown-preview] script').count());
  await admin.screenshot({ path: `${shots}/m6-04-markdown.png`, fullPage: true });
  await editor.getByRole('button', { name: 'Save' }).click();
  await admin.getByRole('cell', { name: 'Scope.md', exact: true }).waitFor();

  // A renamed file is refused with the reason
  fs.copyFileSync(`${fixtures}/scan.png`, '/tmp/renamed-scan.pdf');
  await admin.getByLabel('Document file').setInputFiles('/tmp/renamed-scan.pdf');
  console.log('RENAMED', (await admin.getByRole('alert').filter({ hasText: /does not match|not match/ }).textContent()).trim());
  console.log('TABLE', (await admin.getByRole('table', { name: 'Documents' }).locator('tbody tr').allTextContents()).join(' | '));
  await admin.screenshot({ path: `${shots}/m6-05-refused.png`, fullPage: true });

  // IDOR probe: an unknown document id
  const ghost = await admin.request.get(`${base}/api/v1/documents/00000000-0000-0000-0000-000000000000`);
  console.log('UNKNOWN DOCUMENT', ghost.status());
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
