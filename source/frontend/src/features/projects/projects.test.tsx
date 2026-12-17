import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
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

const session = { state: 'FULL', user: { id: 'u1', username: 'alice', displayName: 'Alice', role: 'USER', mfaEnabled: false } };
const me = () => ({ status: 200, body: session });

const ownerOps = ['PROJECT_READ', 'PROJECT_UPDATE', 'PROJECT_SETTINGS_UPDATE', 'PROJECT_ARCHIVE', 'MEMBER_READ', 'MEMBER_MANAGE',
  'OWNERSHIP_TRANSFER_PROPOSE', 'REQUIREMENT_READ', 'TEST_READ', 'DEFECT_READ', 'APPROVAL_READ', 'JOB_READ'];
const viewerOps = ['PROJECT_READ', 'MEMBER_READ', 'REQUIREMENT_READ'];

function project(overrides: Record<string, unknown> = {}) {
  return {
    id: 'p1', key: 'SHOP', name: 'Web shop', description: 'Online store', state: 'DRAFT', previousState: null,
    autonomyMode: 'APPROVAL_BASED', repositoryMode: 'LOCAL', ownerId: 'u1', ownerName: 'Alice', archivedAt: null,
    createdAt: '2026-10-31T10:00:00Z', updatedAt: '2026-10-31T10:00:00Z', version: 4,
    settings: { targetScope: ['TESTING'], buildCommands: [], testCommands: [], cycleLimit: 5, version: 2 },
    myRole: 'OWNER', allowedOperations: ownerOps, ai: { available: false, reason: 'Cloud AI opt-in is not approved for this project.' },
    pendingTransfer: null, ...overrides,
  };
}

describe('projects', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists my projects and accepts an incoming ownership transfer', async () => {
    let accepted = false;
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects\\?.*': () => ({ status: 200, body: { items: [{ id: 'p1', key: 'SHOP', name: 'Web shop', state: 'DRAFT',
        autonomyMode: 'APPROVAL_BASED', ownerName: 'Bob', myRole: 'CONTRIBUTOR', updatedAt: '2026-10-31T10:00:00Z' }], page: 0, size: 20, total: 1 } }),
      'GET /api/v1/ownership-transfers/incoming': () => ({ status: 200, body: accepted ? [] : [{ id: 't1', projectId: 'p1', projectKey: 'SHOP',
        projectName: 'Web shop', fromUser: 'u2', fromName: 'Bob', toUser: 'u1', status: 'PENDING', createdAt: '2026-10-31T10:00:00Z' }] }),
      'POST /api/v1/ownership-transfers/t1/accept': () => { accepted = true; return { status: 200, body: {} }; },
    });
    renderAt('/projects');
    const table = await screen.findByRole('table', { name: 'Projects' });
    expect(within(table).getByText('Web shop')).toBeInTheDocument();
    expect(within(table).getByText('Contributor')).toBeInTheDocument();
    expect(await screen.findByText(/Bob offers you ownership/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Accept' }));
    await waitFor(() => expect(screen.queryByText(/Bob offers you ownership/)).not.toBeInTheDocument());
  });

  it('creates a project and opens its workspace', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects\\?.*': () => ({ status: 200, body: { items: [], page: 0, size: 20, total: 0 } }),
      'GET /api/v1/ownership-transfers/incoming': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects': () => ({ status: 201, body: project() }),
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project(), headers: { ETag: '"4"' } }),
    });
    renderAt('/projects');
    await userEvent.click(await screen.findByRole('button', { name: 'New project' }));
    await userEvent.type(screen.getByLabelText('Name'), 'Web shop');
    await userEvent.click(screen.getByLabelText('Documentation'));
    await userEvent.click(screen.getByRole('button', { name: 'Create' }));
    expect(await screen.findByRole('heading', { name: /Web shop/ })).toBeInTheDocument();
    const body = calls.find((c) => c.method === 'POST' && c.url === '/api/v1/projects')?.body as Record<string, unknown>;
    expect(body.name).toBe('Web shop');
    expect(body.targetScope).toEqual(['ARCHITECTURE', 'DEVELOPMENT', 'TESTING', 'SECURITY_REVIEW']);
    expect(body.autonomyMode).toBe('APPROVAL_BASED');
  });

  it('shows only the sections the user may see, and the AI unavailability reason', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ myRole: 'VIEWER', allowedOperations: viewerOps }), headers: { ETag: '"4"' } }),
    });
    renderAt('/projects/p1');
    const nav = await screen.findByRole('navigation', { name: 'Project sections' });
    expect(within(nav).getByText('Overview')).toBeInTheDocument();
    expect(within(nav).getByText('Requirements')).toBeInTheDocument();
    expect(within(nav).queryByText('Testing')).not.toBeInTheDocument();
    expect(within(nav).queryByText('Approvals')).not.toBeInTheDocument();
    expect(screen.getByText(/Cloud AI opt-in is not approved/)).toBeInTheDocument();
    expect(screen.getByLabelText('Name')).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Archive' })).not.toBeInTheDocument();
  });

  it('warns that a frozen project blocks agent work', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'FROZEN', previousState: 'DRAFT' }), headers: { ETag: '"4"' } }),
    });
    renderAt('/projects/p1');
    expect(await screen.findByText(/Agent work is blocked until an administrator assigns a new Owner/)).toBeInTheDocument();
  });

  it('lets the owner add a member with a project role', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project(), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/members': () => ({ status: 200, body: [{ userId: 'u1', username: 'alice', displayName: 'Alice', active: true, role: 'OWNER', addedAt: '2026-10-31T10:00:00Z' }] }),
      'GET /api/v1/users/directory\\?.*': () => ({ status: 200, body: [{ id: 'u3', username: 'carol', displayName: 'Carol' }] }),
      'POST /api/v1/projects/p1/members': () => ({ status: 201, body: {} }),
    });
    renderAt('/projects/p1/members');
    await userEvent.type(await screen.findByLabelText('Add a person'), 'car');
    await userEvent.click(await screen.findByText('Carol (carol)'));
    await userEvent.click(screen.getByRole('button', { name: 'Add' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST' && c.url.endsWith('/members'))?.body)
      .toEqual({ userId: 'u3', role: 'CONTRIBUTOR' }));
  });

  it('saves settings with the version the user read', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project(), headers: { ETag: '"4"' } }),
      'PUT /api/v1/projects/p1/settings': () => ({ status: 200, body: {} }),
    });
    renderAt('/projects/p1/settings');
    await userEvent.type(await screen.findByLabelText('Build commands (one per line)'), 'mvn -B verify');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(put.headers.get('If-Match')).toBe('"2"');
    expect(put.body).toEqual({ targetScope: ['TESTING'], buildCommands: ['mvn -B verify'], testCommands: [], cycleLimit: 5 });
  });
});
