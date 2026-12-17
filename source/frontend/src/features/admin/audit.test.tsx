import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import axe from 'axe-core';
import { AppRoutes } from '../../app/App';

type Call = { method: string; url: string; body: unknown; headers: Headers };
type Handler = (call: Call) => { status: number; body?: unknown; headers?: Record<string, string> };

function stubApi(routes: Record<string, Handler>) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    const call = { method, url, body: init?.body ? JSON.parse(String(init.body)) : undefined, headers: new Headers(init?.headers) };
    calls.push(call);
    const key = Object.keys(routes).find((k) => {
      const [m, pattern] = k.split(' ');
      return m === method && new RegExp(`^${pattern}$`).test(url);
    });
    if (!key) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404 });
    const { status, body, headers } = (routes[key] as Handler)(call);
    return new Response(status === 204 ? null : JSON.stringify(body ?? {}), { status, headers });
  }));
  return calls;
}

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}


const user = { state: 'FULL', user: { id: 'u1', username: 'alice', displayName: 'Alice', role: 'USER', mfaEnabled: false } };
const admin = { state: 'FULL', user: { id: 'a1', username: 'root', displayName: 'Root', role: 'ADMIN', mfaEnabled: true } };
const me = (s = user) => () => ({ status: 200, body: s });

/** WCAG 2.1 A/AA checks with axe-core; colour contrast needs a real browser and is checked in the browser smoke. */
async function expectAccessible(container: HTMLElement) {
  const result = await axe.run(container, {
    runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] },
    rules: { 'color-contrast': { enabled: false } },
  });
  expect(result.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
}

const records = [
  { seq: 42, occurredAt: '2026-11-13T10:00:00Z', actorId: '11111111-2222-3333-4444-555555555555', actorType: 'USER', eventType: 'PROJECT_CREATED',
    projectId: 'p1aaaaaa-0000-0000-0000-000000000000', target: { name: 'Shop' }, outcome: 'SUCCESS', correlationId: 'c1' },
  { seq: 41, occurredAt: '2026-11-13T09:59:00Z', actorId: null, actorType: 'SYSTEM', eventType: 'JOB_FINISHED', projectId: null,
    target: { status: 'FAILED' }, outcome: 'FAILURE', correlationId: 'c2' },
];

describe('audit log', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('searches with filters, links the export and verifies the chain, accessibly', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/audit\\?&page=0&size=50': () => ({ status: 200, body: { items: records, page: 0, size: 50, total: 120 } }),
      'GET /api/v1/admin/audit\\?eventType=PROJECT_CREATED&page=0&size=50': () => ({ status: 200, body: { items: [records[0]], page: 0, size: 50, total: 1 } }),
      'GET /api/v1/admin/audit\\?&page=1&size=50': () => ({ status: 200, body: { items: [], page: 1, size: 50, total: 120 } }),
      'POST /api/v1/admin/audit/verify': () => ({ status: 200, body: { intact: true, recordsChecked: 121, firstBrokenSeq: null } }),
    });
    const { container } = renderAt('/admin/audit');
    const table = await screen.findByRole('table', { name: 'Audit records' });
    expect(await within(table).findByText('PROJECT_CREATED')).toBeInTheDocument();
    expect(screen.getByText('120 records')).toBeInTheDocument();
    expect(within(table).getByText('SYSTEM')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Older' }));
    await waitFor(() => expect(calls.some((c) => c.url.includes('page=1'))).toBe(true));
    await userEvent.type(screen.getByLabelText('Event type'), 'project_created');
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await waitFor(() => expect(screen.getByText('1 records')).toBeInTheDocument());
    expect(screen.getByRole('link', { name: 'Export CSV' })).toHaveAttribute('href', '/api/v1/admin/audit/export?eventType=PROJECT_CREATED');
    await userEvent.click(screen.getByRole('button', { name: 'Verify hash chain' }));
    expect(await screen.findByText('The chain is intact: 121 records checked.')).toBeInTheDocument();
    await expectAccessible(container);
  });

  it('shows retention and the operator archives, and an archived chain as intact', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/audit\\?&page=0&size=50': () => ({ status: 200, body: { items: [], page: 0, size: 50, total: 0 } }),
      'GET /api/v1/admin/audit/retention': () => ({ status: 200, body: { retentionDays: 365, pastRetention: 12, oldestRecordAt: '2025-11-01T00:00:00Z',
        archives: [{ firstSeq: 1, lastSeq: 900, records: 900, oldestAt: '2024-01-01T00:00:00Z', newestAt: '2024-12-31T00:00:00Z',
          name: 'audit-1-900-20251101T000000Z', sha256: 'a'.repeat(64), archivedAt: '2025-11-01T01:00:00Z' }] } }),
      'POST /api/v1/admin/audit/verify': () => ({ status: 200, body: { intact: true, recordsChecked: 40, firstBrokenSeq: null, archivedThroughSeq: 900 } }),
    });
    const { container } = renderAt('/admin/audit');
    expect(await screen.findByText(/12 record\(s\) are older and can be archived/)).toBeInTheDocument();
    expect(within(screen.getByRole('table', { name: 'Audit archives' })).getByText('audit-1-900-20251101T000000Z')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Verify hash chain' }));
    expect(await screen.findByText(/records up to 900 are archived/)).toBeInTheDocument();
    await expectAccessible(container);
  });

  it('reports a broken chain', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/audit\\?&page=0&size=50': () => ({ status: 200, body: { items: [], page: 0, size: 50, total: 0 } }),
      'POST /api/v1/admin/audit/verify': () => ({ status: 200, body: { intact: false, recordsChecked: 77, firstBrokenSeq: 13 } }),
    });
    renderAt('/admin/audit');
    await userEvent.click(await screen.findByRole('button', { name: 'Verify hash chain' }));
    expect(await screen.findByText('The chain is broken at record 13 (77 checked).')).toBeInTheDocument();
  });
});
