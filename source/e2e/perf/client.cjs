// Minimal AI-SEP API client for the Phase 6 performance and reliability runs: session cookie, CSRF
// header from the XSRF-TOKEN cookie, JSON bodies. The drill hosts use a self-signed certificate, so
// the caller sets NODE_TLS_REJECT_UNAUTHORIZED=0 for these test clients only.
const crypto = require('crypto');

function b32(s) { const a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of s.replace(/=+$/, '')) bits += a.indexOf(c).toString(2).padStart(5, '0');
  const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret, offset = 0) { const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000) + offset));
  const h = crypto.createHmac('sha1', b32(secret)).update(msg).digest(); const o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0'); }

class Client {
  constructor(base) { this.base = base; this.cookies = {}; }
  cookieHeader() { return Object.entries(this.cookies).map(([k, v]) => `${k}=${v}`).join('; '); }
  keep(res) {
    for (const c of res.headers.getSetCookie?.() ?? []) {
      const [pair] = c.split(';'); const i = pair.indexOf('=');
      const k = pair.slice(0, i); const v = pair.slice(i + 1);
      if (v === '' || /Max-Age=0/i.test(c)) delete this.cookies[k]; else this.cookies[k] = v;
    }
  }
  async req(method, path, body, headers = {}, raw = false) {
    const h = { Cookie: this.cookieHeader(), ...headers };
    if (this.cookies['XSRF-TOKEN']) h['X-XSRF-TOKEN'] = decodeURIComponent(this.cookies['XSRF-TOKEN']);
    let payload;
    if (body instanceof Buffer || body instanceof Uint8Array || (body && body.constructor?.name === 'FormData')) payload = body;
    else if (body !== undefined && body !== null) { payload = JSON.stringify(body); h['Content-Type'] = 'application/json'; }
    const res = await fetch(this.base + path, { method, headers: h, body: payload, redirect: 'manual' });
    this.keep(res);
    if (raw) return res;
    const text = await res.text();
    let json = null; try { json = JSON.parse(text); } catch { /* not JSON */ }
    return { status: res.status, body: json, text, headers: res.headers };
  }
  async must(label, p, ...ok) {
    const r = await p;
    if (!ok.includes(r.status)) throw new Error(`${label}: ${r.status} ${r.text.slice(0, 300)}`);
    return r.body;
  }
  async prime() { if (!this.cookies['XSRF-TOKEN']) await this.req('GET', '/api/v1/auth/me'); }
  async login(username, password, secret) {
    await this.prime();
    const r = await this.must('login ' + username, this.req('POST', '/api/v1/auth/login', { username, password }), 200);
    if (r.state === 'MFA_PENDING') {
      for (const off of [0, -1, 1]) {
        const v = await this.req('POST', '/api/v1/auth/mfa/verify', { code: totp(secret, off) });
        if (v.status === 200) return v.body;
      }
      throw new Error('MFA verification failed for ' + username);
    }
    return r;
  }
}

module.exports = { Client, totp };
