// Browser smoke test of M10 source control against a running AI-SEP:
// first admin (setup + MFA) grants itself the Developer capability -> local project -> source ZIP
// imported in the Development section -> files, history, branches and repository log browsed ->
// a hostile ZIP (path traversal) is refused -> source archive downloaded -> a GitHub project shows
// the connection form and refuses a non-HTTPS server URL. Pushes, authorizations and the GitHub/
// GitLab adapters are covered by LocalRepositoryIT and RemoteProvidersIT.
// Usage: AISEP_BOOTSTRAP_TOKEN_FILE=<storage>/bootstrap/token [AISEP_URL=...] [AISEP_SHOTS=dir] node source-smoke.cjs
const { chromium } = require('playwright');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const os = require('os');
const base = process.env.AISEP_URL || 'http://localhost:8080';
const shots = process.env.AISEP_SHOTS || '.';
const token = fs.readFileSync(process.env.AISEP_BOOTSTRAP_TOKEN_FILE, 'utf8').trim();
const adminPw = 'Smoke-' + crypto.randomBytes(9).toString('hex');

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

// Minimal ZIP writer (stored entries) with Unix modes, so the smoke needs no extra package.
function crc32(buf) { let c, crc = 0xffffffff; for (const b of buf) { c = (crc ^ b) & 0xff; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; crc = (crc >>> 8) ^ c; } return (crc ^ 0xffffffff) >>> 0; }
function zip(files) {
  const locals = []; const centrals = []; let offset = 0;
  for (const [name, content, mode] of files) {
    const data = Buffer.from(content); const nameBuf = Buffer.from(name); const crc = crc32(data);
    const local = Buffer.alloc(30); local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18); local.writeUInt32LE(data.length, 22); local.writeUInt16LE(nameBuf.length, 26);
    const central = Buffer.alloc(46); central.writeUInt32LE(0x02014b50, 0); central.writeUInt16LE(0x0314, 4); central.writeUInt16LE(20, 6);
    central.writeUInt32LE(crc, 16); central.writeUInt32LE(data.length, 20); central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28); central.writeUInt32LE(((mode || 0o100644) << 16) >>> 0, 38); central.writeUInt32LE(offset, 42);
    locals.push(local, nameBuf, data); centrals.push(central, nameBuf); offset += 30 + nameBuf.length + data.length;
  }
  const cd = Buffer.concat(centrals); const end = Buffer.alloc(22); end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(files.length, 8); end.writeUInt16LE(files.length, 10); end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, cd, end]);
}

(async () => {
  const browser = await chromium.launch();
  const admin = await (await browser.newContext({ acceptDownloads: true })).newPage();
  const step = (m) => console.log('STEP', m, '->', admin.url());
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'source-smoke-'));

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
  step('signed in');

  const call = (method, url, body) => admin.evaluate(async ([m, u, b]) => {
    const csrf = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
    const r = await fetch(u, { method: m, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(csrf) }, body: b ? JSON.stringify(b) : undefined });
    return { status: r.status, body: await r.json().catch(() => null) };
  }, [method, url, body]);
  const me = (await call('GET', '/api/v1/auth/me')).body.user;
  console.log('GRANT DEVELOPER', (await call('PUT', `/api/v1/admin/users/${me.id}/capabilities/DEVELOPER`, { reason: 'smoke' })).status);

  // Local project and import
  await admin.getByRole('link', { name: 'Projects', exact: true }).click();
  await admin.getByRole('button', { name: 'New project' }).click();
  await admin.getByRole('dialog').getByLabel('Name').fill('Bakery');
  await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click();
  await admin.getByRole('heading', { name: /Bakery/ }).waitFor();
  const projectId = admin.url().split('/projects/')[1].split('/')[0];
  await admin.reload();
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Development' }).click();
  await admin.getByText('Local repository', { exact: true }).first().waitFor();
  await admin.screenshot({ path: `${shots}/m10-01-empty.png`, fullPage: true });

  const source = path.join(tmp, 'bakery-1.0.zip');
  fs.writeFileSync(source, zip([
    ['bakery-1.0/README.md', '# Bakery\n\nOrders for bread and cakes.\n'],
    ['bakery-1.0/src/Order.java', 'public class Order {\n  String item;\n  int quantity;\n}\n'],
    ['bakery-1.0/build.sh', '#!/bin/sh\necho build\n', 0o100755],
    ['bakery-1.0/.gitignore', 'target/\n'],
  ]));
  await admin.getByLabel('Archive file').setInputFiles(source);
  await admin.getByRole('button', { name: 'Import', exact: true }).click();
  console.log('IMPORT', (await admin.getByText(/Imported \d+ file/).textContent()).trim());
  await admin.getByRole('tab', { name: 'Files' }).waitFor();
  await admin.getByRole('button', { name: 'src/' }).click();
  await admin.getByRole('button', { name: 'Order.java' }).click();
  console.log('FILE', (await admin.getByLabel('File content').textContent()).split('\n')[0]);
  await admin.screenshot({ path: `${shots}/m10-02-files.png`, fullPage: true });

  await admin.getByRole('tab', { name: 'History' }).click();
  await admin.getByRole('table', { name: 'Commits' }).getByText('Import bakery-1.0.zip').click();
  console.log('COMMIT', (await admin.getByRole('table', { name: 'Commits' }).locator('tbody tr').first().textContent()).replace(/\s+/g, ' '));
  await admin.screenshot({ path: `${shots}/m10-03-history.png`, fullPage: true });
  await admin.getByRole('tab', { name: 'Branches' }).click();
  console.log('BRANCHES', (await admin.getByRole('table', { name: 'Branches' }).locator('tbody tr').allTextContents()).join(' | '));

  // A hostile archive is refused
  const evil = path.join(tmp, 'evil.zip');
  fs.writeFileSync(evil, zip([['../../etc/cron.d/evil', '* * * * * root rm -rf /\n']]));
  await admin.getByLabel('Archive file').setInputFiles(evil);
  await admin.getByRole('button', { name: 'Import', exact: true }).click();
  console.log('REFUSED', (await admin.getByRole('alert').filter({ hasText: 'not allowed' }).textContent()).trim());
  await admin.screenshot({ path: `${shots}/m10-04-refused.png`, fullPage: true });
  await admin.getByRole('tab', { name: 'Pull requests and log' }).click();
  await admin.getByRole('table', { name: 'Repository operations' }).locator('tbody tr').nth(1).waitFor();
  console.log('LOG', (await admin.getByRole('table', { name: 'Repository operations' }).locator('tbody tr').allTextContents())
    .map((t) => t.replace(/\s+/g, ' ')).join(' | '));
  await admin.screenshot({ path: `${shots}/m10-05-log.png`, fullPage: true });

  const [download] = await Promise.all([admin.waitForEvent('download'),
    admin.getByRole('link', { name: 'Download source (ZIP)' }).click()]);
  const archive = fs.readFileSync(await download.path());
  console.log('ARCHIVE', download.suggestedFilename(), archive.length, 'bytes, zip magic', archive.subarray(0, 2).toString(),
    'has Order.java', archive.includes(Buffer.from('src/Order.java')));

  // A GitHub project: the connection form, and a non-HTTPS server URL is refused
  await admin.getByRole('link', { name: 'Projects', exact: true }).click();
  await admin.getByRole('button', { name: 'New project' }).click();
  const dialog = admin.getByRole('dialog');
  await dialog.getByLabel('Name').fill('Storefront');
  await dialog.getByLabel('Repository').click();
  await admin.getByRole('option', { name: 'GitHub' }).click();
  await dialog.getByRole('button', { name: 'Create' }).click();
  await admin.getByRole('heading', { name: /Storefront/ }).waitFor();
  await admin.getByRole('navigation', { name: 'Project sections' }).getByRole('link', { name: 'Development' }).click();
  await admin.getByRole('button', { name: 'Check and save' }).waitFor();
  await admin.getByLabel('Server URL').fill('http://git.example.internal');
  await admin.getByLabel('Authentication').click();
  await admin.getByRole('option', { name: 'Fine-grained personal access token' }).click();
  await admin.getByLabel('Access token').fill('github_pat_example_not_real');
  await admin.getByRole('button', { name: 'Check and save' }).click();
  console.log('GITHUB URL CHECK', (await admin.getByRole('alert').filter({ hasText: 'https' }).textContent()).trim());
  console.log('TOKEN FIELD CLEARED?', await admin.getByLabel('Access token').inputValue() === '' ? 'yes' : 'no (kept for correction)');
  await admin.screenshot({ path: `${shots}/m10-06-github.png`, fullPage: true });
  const repoView = await call('GET', admin.url().replace(base, '').replace(/\/projects\/([^/]+).*/, '/api/v1/projects/$1/repository'));
  console.log('GITHUB STORED', repoView.body.connectionStatus, repoView.body.configured, 'secret in response:',
    JSON.stringify(repoView.body).includes('github_pat_example_not_real'));
  console.log('PROJECT', projectId);
  await browser.close();
})().catch((e) => { console.error('FAILED', e.message); process.exit(1); });
