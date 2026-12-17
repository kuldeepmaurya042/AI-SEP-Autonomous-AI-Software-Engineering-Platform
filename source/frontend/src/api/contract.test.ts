/**
 * API contract check (ADR-17): every request the frontend makes matches an operation in the OpenAPI
 * document generated from the backend code. The backend's OpenApiIT keeps `openapi.json` identical
 * to the code, so an endpoint renamed, removed or given another method in the backend fails here.
 *
 * Two complementary checks:
 * 1. Every exported function of the API modules is called with stand-in arguments while fetch is
 *    recorded; each recorded method and URL must match a documented operation.
 * 2. Every `/api/v1/...` path literal anywhere in the source (raw fetch, EventSource, download links)
 *    must match a documented path.
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import spec from './openapi.json';

const here = dirname(fileURLToPath(import.meta.url));
const src = join(here, '..');

type Operation = { method: string; pattern: RegExp; path: string };
const operations: Operation[] = [];
for (const [path, item] of Object.entries((spec as { paths: Record<string, Record<string, unknown>> }).paths)) {
  const pattern = new RegExp('^' + path.replace(/[.*+?^$()|[\]\\]/g, '\\$&').replace(/\{[^}]+\}/g, '[^/]+') + '$');
  for (const method of Object.keys(item)) operations.push({ method: method.toUpperCase(), pattern, path });
}

function documented(method: string | null, url: string): boolean {
  const path = url.split('?')[0]?.split('#')[0] ?? '';
  if (operations.some((o) => (method === null || o.method === method) && o.pattern.test(path))) return true;
  // A stand-in argument (p0, p1, ...) may fill a fixed segment chosen by the caller, such as
  // adminApi.action(id, 'lock'); it then matches any segment, but every other segment must match.
  const segments = path.split('/');
  return operations.some((o) => {
    if (method !== null && o.method !== method) return false;
    const want = o.path.split('/');
    return want.length === segments.length
      && want.every((w, i) => w === segments[i] || /^\{.+\}$/.test(w) || /^p\d+$/.test(segments[i] ?? ''));
  });
}

/** A stand-in argument: any property is another stand-in, and it turns into a path segment. */
function standIn(name: string): unknown {
  const target = function () {} as unknown as object;
  return new Proxy(target, {
    get(_t, key) {
      if (key === Symbol.toPrimitive || key === 'toString' || key === 'valueOf') return () => name;
      if (key === 'toJSON') return () => ({});
      if (key === 'then') return undefined; // not a promise
      if (key === Symbol.iterator) return function* () {};
      if (key === 'length') return 0;
      return standIn(name);
    },
    apply() {
      return standIn(name);
    },
    ownKeys() {
      return [];
    },
  });
}

const modules = (import.meta as ImportMeta & { glob: (p: string[], o: { eager: true }) => unknown }).glob(['./*.ts', '!./*.test.ts', '!./client.ts', '!./generated.ts'], { eager: true }) as Record<
  string,
  Record<string, unknown>
>;

afterEach(() => vi.unstubAllGlobals());

describe('API contract against the generated OpenAPI document', () => {
  it('covers a realistic number of operations', () => {
    expect(operations.length).toBeGreaterThan(200);
  });

  it('every API module function calls a documented operation', async () => {
    const calls: { fn: string; method: string; url: string }[] = [];
    let current = '';
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ fn: current, method: (init?.method ?? 'GET').toUpperCase(), url: String(url) });
        return new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json', ETag: '"1"' } });
      }),
    );
    let functions = 0;
    const members: [string, unknown][] = [];
    for (const [file, mod] of Object.entries(modules)) {
      for (const [name, value] of Object.entries(mod)) {
        if (typeof value === 'function') members.push([`${file}#${name}`, value]);
        // The API modules export objects of request functions (projectsApi.create, ...).
        else if (value && typeof value === 'object' && !Array.isArray(value))
          for (const [m, f] of Object.entries(value)) if (typeof f === 'function') members.push([`${file}#${name}.${m}`, f]);
      }
    }
    {
      for (const [name, value] of members) {
        if (typeof value !== 'function' || /#[A-Z]/.test(name) || /#use/.test(name)) continue;
        functions++;
        current = name;
        const args = Array.from({ length: Math.max(value.length, 4) }, (_, i) => standIn(`p${i}`));
        try {
          const result = (value as (...a: unknown[]) => unknown)(...args);
          if (result instanceof Promise) await result.catch(() => undefined);
        } catch {
          // A helper that is not a request (formatting, labels) may refuse stand-ins.
        }
      }
    }
    expect(functions).toBeGreaterThan(100);
    expect(calls.length).toBeGreaterThan(150);
    const undocumented = calls.filter((c) => !documented(c.method, c.url)).map((c) => `${c.fn}: ${c.method} ${c.url}`);
    expect(undocumented).toEqual([]);
  });

  it('every /api/v1 path written in the source is documented', () => {
    const files: string[] = [];
    const walk = (dir: string) => {
      for (const entry of readdirSync(dir)) {
        const full = join(dir, entry);
        if (statSync(full).isDirectory()) walk(full);
        else if (/\.(ts|tsx)$/.test(entry) && !/\.test\.tsx?$/.test(entry) && !full.includes(`${join('src', 'test')}`)) files.push(full);
      }
    };
    walk(src);
    const found: string[] = [];
    for (const file of files) {
      const text = readFileSync(file, 'utf8');
      for (const m of text.matchAll(/['`](\/api\/v1\/[^'`\s]*)['`]/g)) {
        // Template expressions become one segment; a path ending in an expression may end in a query string.
        const path = (m[1] ?? '').replace(/\$\{[^}]*\}/g, 'x').split('?')[0] ?? '';
        if (path.endsWith('/')) continue; // a prefix joined with more segments later
        found.push(`${file.slice(src.length + 1)}: ${path}`);
      }
    }
    expect(found.length).toBeGreaterThan(50);
    // A path may also be a base that the module joins with more segments (const base = '/api/v1/admin/ai').
    const isPrefix = (p: string) => operations.some((o) => o.path.startsWith(p + '/'));
    const unknown = found.filter((f) => {
      const path = f.split(': ')[1] ?? '';
      return !documented(null, path) && !isPrefix(path);
    });
    expect(unknown).toEqual([]);
  });
});
