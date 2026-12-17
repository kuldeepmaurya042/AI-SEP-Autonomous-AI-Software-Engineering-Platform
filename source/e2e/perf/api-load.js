// Phase 6 S4 k6 load: NFR-PERF-01 (p95 <= 300 ms, p99 <= 1 s for non-AI read and write endpoints at
// 100 concurrent users) and the API part of NFR-CAP-01. Each virtual user signs in as its own AI-SEP
// user, then repeatedly reads the dashboard, notifications, its projects and their requirements and
// documents, and writes its notification preferences and (as owner) the project description.
// Usage: k6 run -e AISEP_URL=https://172.30.0.10:8443 -e STATE=state.json -e DURATION=5m api-load.js
import http from 'k6/http';
import { check, sleep } from 'k6';

const base = __ENV.AISEP_URL;
const st = JSON.parse(open(__ENV.STATE));

export const options = {
  insecureSkipTLSVerify: true,
  // Each virtual user keeps its session across iterations, as a browser does.
  noCookiesReset: true,
  scenarios: { users: { executor: 'constant-vus', vus: 100, duration: __ENV.DURATION || '5m' } },
  thresholds: {
    'http_req_duration{kind:read}': ['p(95)<=300', 'p(99)<=1000'],
    'http_req_duration{kind:write}': ['p(95)<=300', 'p(99)<=1000'],
    'checks': ['rate>0.999'],
    'http_req_failed{kind:read}': ['rate<0.001'],
    'http_req_failed{kind:write}': ['rate<0.001'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'],
};

function xsrf() {
  const c = http.cookieJar().cookiesForURL(base)['XSRF-TOKEN'];
  return c && c.length ? decodeURIComponent(c[0]) : '';
}
function json(method, path, body, kind, extra) {
  const headers = Object.assign({ 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf() }, extra || {});
  return http.request(method, base + path, body === undefined ? null : JSON.stringify(body), { headers, tags: { kind, name: kind + ' ' + (extra && extra.name ? extra.name : path.replace(/[0-9a-f-]{36}/g, ':id')) } });
}

let signedIn = false;
let mine = [];
let me;

export default function () {
  if (!signedIn) {
    me = st.users[(__VU - 1) % st.users.length];
    http.get(base + '/api/v1/auth/me', { tags: { kind: 'session' } });
    const r = json('POST', '/api/v1/auth/login', { username: me.username, password: me.password }, 'session');
    check(r, { 'signed in': (x) => x.status === 200 });
    mine = st.projects.filter((p) => p.owner === me.username || p.members.indexOf(me.username) >= 0);
    signedIn = r.status === 200;
    if (!signedIn) { sleep(5); return; }
  }
  const reads = [json('GET', '/api/v1/dashboard/me', undefined, 'read'), json('GET', '/api/v1/notifications/unread-count', undefined, 'read'),
    json('GET', '/api/v1/notifications', undefined, 'read'), json('GET', '/api/v1/projects', undefined, 'read')];
  if (mine.length) {
    const p = mine[Math.floor(Math.random() * mine.length)];
    reads.push(json('GET', `/api/v1/projects/${p.id}`, undefined, 'read'));
    reads.push(json('GET', `/api/v1/projects/${p.id}/requirements`, undefined, 'read'));
    reads.push(json('GET', `/api/v1/projects/${p.id}/documents`, undefined, 'read'));
  }
  for (const r of reads) check(r, { 'read ok': (x) => x.status === 200 });
  sleep(1);
  // Writes: preferences (version-checked) and, for owners, the project description (If-Match).
  const prefs = json('GET', '/api/v1/notifications/preferences', undefined, 'read');
  if (prefs.status === 200) {
    const body = prefs.json();
    const w = json('PUT', '/api/v1/notifications/preferences', { emailEnabled: !body.emailEnabled, types: body.types || [], version: body.version }, 'write');
    check(w, { 'preferences saved or stale': (x) => x.status === 200 || x.status === 409 });
  }
  const owned = mine.filter((p) => p.owner === me.username);
  if (owned.length) {
    const p = owned[0];
    const g = json('GET', `/api/v1/projects/${p.id}`, undefined, 'read');
    if (g.status === 200) {
      const w = json('PATCH', `/api/v1/projects/${p.id}`, { description: 'Load test ' + Date.now() }, 'write', { 'If-Match': g.headers['Etag'] || g.headers['ETag'], name: '/api/v1/projects/:id' });
      check(w, { 'project saved or stale': (x) => x.status === 200 || x.status === 409 });
    }
  }
  sleep(1);
}
