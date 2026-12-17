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

const notification = (id: string, read: boolean, extra: Record<string, unknown> = {}) => ({
  id, type: 'APPROVAL_PENDING', typeLabel: 'Approvals pending', projectId: 'p1', title: `Approval requested ${id}`,
  body: 'SHOP Web shop: the architecture awaits your decision.', link: '/projects/p1/approvals',
  createdAt: new Date(Date.now() - 120_000).toISOString(), readAt: read ? '2026-11-12T10:00:00Z' : null, emailStatus: 'NOT_REQUESTED',
  ...extra,
});

const panels = [
  { key: 'my-projects', title: 'My projects', rows: [{ label: 'SHOP Web shop', detail: 'In progress · Owner', status: 'INFO', link: '/projects/p1' }], total: 1, empty: 'None', order: 1 },
  { key: 'awaiting-answer', title: 'Awaiting my answer', rows: [], total: 0, empty: 'No questions await your answer.', order: 2 },
  { key: 'awaiting-decision', title: 'Awaiting my decision', rows: [{ label: 'Architecture · SHOP Web shop', detail: 'Package v2', status: 'WARNING', link: '/projects/p1/approvals' }], total: 12, empty: '', order: 3 },
  { key: 'my-jobs', title: 'My jobs', rows: [{ label: 'Execution build', detail: 'Failed', status: 'ALERT', link: null }], total: 1, empty: '', order: 4 },
  ...['execution-progress', 'test-results', 'open-defects', 'security-findings', 'release-readiness', 'my-ai-usage'].map((k, i) => (
    { key: k, title: `Panel ${k}`, rows: [], total: 0, empty: `Nothing for ${k}.`, order: 5 + i })),
];

const indicators = ['users', 'projects', 'jobs', 'agent-sessions', 'ai-spend', 'opt-ins', 'approvals', 'execution-host',
  'security-events', 'uploads', 'storage', 'notifications'].map((k, i) => ({
  key: k, title: `Indicator ${k}`, status: i === 7 ? 'ALERT' : i === 5 ? 'WARNING' : 'OK', headline: `${i} things`,
  metrics: [{ label: 'Metric', value: String(i) }], link: i % 2 ? '/admin/users' : null, order: i + 1,
}));

describe('notification centre', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the unread count, lists the latest, opens one and marks all read', async () => {
    let items = [notification('n1', false), notification('n2', true)];
    const calls = stubApi({
      'GET /api/v1/auth/me': me(),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: items.filter((n) => !n.readAt).length } }),
      'GET /api/v1/notifications\\?unreadOnly=false&limit=8': () => ({ status: 200, body: { items, unreadCount: 1 } }),
      'POST /api/v1/notifications/n1/read': () => { items = items.map((n) => ({ ...n, readAt: '2026-11-12T11:00:00Z' })); return { status: 200, body: { unreadCount: 0 } }; },
      'POST /api/v1/notifications/read-all': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/dashboard/me': () => ({ status: 200, body: { generatedAt: '2026-11-12T10:00:00Z', panels } }),
      'GET /api/v1/me/access': () => ({ status: 200, body: { capabilities: [] } }),
    });
    renderAt('/');
    const bell = await screen.findByRole('button', { name: 'Notifications, 1 unread' });
    await userEvent.click(bell);
    const dialog = await screen.findByRole('dialog', { name: 'Notifications' });
    expect(await within(dialog).findByText('Approval requested n1')).toBeInTheDocument();
    expect(within(dialog).getAllByText('2 min ago')).toHaveLength(2);
    expect(within(dialog).getByText('(unread)', { exact: false })).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Mark all read' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/read-all'))).toBe(true));
    await userEvent.click(within(dialog).getByText('Approval requested n1'));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/n1/read'))).toBe(true));
    expect(await screen.findByRole('button', { name: 'Notifications' })).toBeInTheDocument();
  });

  it('refreshes when a notification arrives on the event stream', async () => {
    const listeners: Record<string, (m: MessageEvent) => void> = {};
    class StreamStub {
      url: string;
      constructor(url: string) { this.url = url; }
      addEventListener(type: string, l: (m: MessageEvent) => void) { listeners[type] = l; }
      removeEventListener() {}
      close() {}
    }
    vi.stubGlobal('EventSource', StreamStub);
    let unread = 0;
    stubApi({
      'GET /api/v1/auth/me': me(),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: unread } }),
      'GET /api/v1/dashboard/me': () => ({ status: 200, body: { generatedAt: '2026-11-12T10:00:00Z', panels } }),
      'GET /api/v1/me/access': () => ({ status: 200, body: { capabilities: [] } }),
    });
    renderAt('/');
    expect(await screen.findByRole('button', { name: 'Notifications' })).toBeInTheDocument();
    await waitFor(() => expect(listeners.notification).toBeDefined());
    unread = 3;
    listeners.notification?.(new MessageEvent('notification', { data: JSON.stringify({ id: 'n9', title: 'New' }) }));
    expect(await screen.findByRole('button', { name: 'Notifications, 3 unread' })).toBeInTheDocument();
  });

  it('lists every notification and saves e-mail settings with their version', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me(),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 1 } }),
      'GET /api/v1/notifications\\?unreadOnly=false&limit=100': () => ({ status: 200, body: { items: [notification('n1', false, { emailStatus: 'SENT' }), notification('n2', true, { emailStatus: 'FAILED' })], unreadCount: 1 } }),
      'GET /api/v1/notifications\\?unreadOnly=true&limit=100': () => ({ status: 200, body: { items: [notification('n1', false)], unreadCount: 1 } }),
      'POST /api/v1/notifications/n1/read': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/notifications/preferences': () => ({ status: 200, body: { emailEnabled: false, types: [], version: 3, emailAvailable: true,
        availableTypes: [{ key: 'APPROVAL_PENDING', label: 'Approvals pending' }, { key: 'JOB_FAILED', label: 'Job failed' }] } }),
      'PUT /api/v1/notifications/preferences': (c) => ({ status: 200, body: { ...(c.body as object), version: 4, emailAvailable: true,
        availableTypes: [{ key: 'APPROVAL_PENDING', label: 'Approvals pending' }, { key: 'JOB_FAILED', label: 'Job failed' }] } }),
    });
    const { container } = renderAt('/notifications');
    const list = await screen.findByRole('list', { name: 'Notifications' });
    expect(await within(list).findByText('Approval requested n1')).toBeInTheDocument();
    expect(within(list).getByText('E-mailed')).toBeInTheDocument();
    expect(within(list).getByText('E-mail failed')).toBeInTheDocument();
    await userEvent.click(within(list).getByRole('button', { name: 'Mark read' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/n1/read'))).toBe(true));
    await userEvent.click(screen.getByLabelText('Unread only'));
    await waitFor(() => expect(calls.some((c) => c.url.includes('unreadOnly=true'))).toBe(true));

    const approvals = screen.getByLabelText('Approvals pending');
    expect(approvals).toBeDisabled();
    await userEvent.click(screen.getByLabelText('Also send notifications by e-mail'));
    await userEvent.click(approvals);
    await userEvent.click(screen.getByRole('button', { name: 'Save e-mail settings' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')?.body).toEqual({ emailEnabled: true, types: ['APPROVAL_PENDING'], version: 3 }));
    expect(await screen.findByText('E-mail settings saved.')).toBeInTheDocument();
    await expectAccessible(container);
  });

  it('explains when e-mail is not configured', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/notifications\\?unreadOnly=false&limit=100': () => ({ status: 200, body: { items: [], unreadCount: 0 } }),
      'GET /api/v1/notifications/preferences': () => ({ status: 200, body: { emailEnabled: false, types: [], version: 0, emailAvailable: false, availableTypes: [] } }),
    });
    renderAt('/notifications');
    expect(await screen.findByText(/E-mail is not configured on this server/)).toBeInTheDocument();
    expect(screen.getByText('Nothing here.')).toBeInTheDocument();
    expect(screen.getByLabelText('Also send notifications by e-mail')).toBeDisabled();
  });
});

describe('dashboards', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the user dashboard panels with links, statuses and empty texts, accessibly', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/dashboard/me': () => ({ status: 200, body: { generatedAt: '2026-11-12T10:00:00Z', panels } }),
      'GET /api/v1/me/access': () => ({ status: 200, body: { capabilities: [{ key: 'TESTER', label: 'Tester' }] } }),
      'GET /api/v1/system/info': () => ({ status: 200, body: { name: 'AI-SEP', version: '0.1.0', status: 'UP' } }),
    });
    const { container } = renderAt('/');
    const region = await screen.findByRole('region', { name: 'My dashboard' });
    expect(await within(region).findByRole('heading', { name: 'My projects' })).toBeInTheDocument();
    expect(within(region).getAllByRole('heading', { level: 2 })).toHaveLength(10);
    expect(within(region).getByRole('link', { name: 'SHOP Web shop' })).toHaveAttribute('href', '/projects/p1');
    expect(within(region).getByRole('heading', { name: 'Awaiting my decision (1 of 12)' })).toBeInTheDocument();
    expect(within(region).getByText('No questions await your answer.')).toBeInTheDocument();
    expect(within(region).getByText('Alert')).toBeInTheDocument();
    expect(within(region).getByText('Needs attention')).toBeInTheDocument();
    expect(screen.getByText('Tester')).toBeInTheDocument();
    await expectAccessible(container);
  });

  it('shows twelve indicators to an administrator, accessibly, and no admin dashboard to others', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/dashboard/admin': () => ({ status: 200, body: { generatedAt: '2026-11-12T10:00:00Z', indicators } }),
    });
    const { container, unmount } = renderAt('/admin');
    expect(await screen.findByRole('heading', { name: 'Administration dashboard' })).toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Indicator users' })).toBeInTheDocument();
    expect(screen.getAllByRole('region')).toHaveLength(12);
    expect(screen.getByRole('region', { name: 'Indicator execution-host' })).toHaveTextContent('Alert');
    expect(screen.getByRole('region', { name: 'Indicator opt-ins' })).toHaveTextContent('Needs attention');
    expect(screen.getAllByRole('link', { name: /^Open Indicator/ })[0]).toHaveAttribute('href', '/admin/users');
    expect(screen.getByRole('link', { name: 'Dashboard' })).toHaveAttribute('href', '/admin');
    await expectAccessible(container);
    unmount();
    vi.unstubAllGlobals();

    stubApi({ 'GET /api/v1/auth/me': me(), 'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }) });
    renderAt('/admin');
    await screen.findByRole('button', { name: 'Notifications' });
    expect(screen.queryByRole('heading', { name: 'Administration dashboard' })).toBeNull();
  });
});
