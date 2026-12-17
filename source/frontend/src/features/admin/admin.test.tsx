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
    const handler = routes[key] as Handler;
    const { status, body, headers } = handler(call);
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

const adminSession = {
  state: 'FULL',
  user: { id: 'a1', username: 'root', displayName: 'Root Admin', role: 'ADMIN', mfaEnabled: true },
};
const alice = {
  id: 'u1', username: 'alice', email: 'alice@example.test', displayName: 'Alice', role: 'USER', status: 'ACTIVE',
  mfaEnabled: false, mfaRequired: false, mustChangePassword: false, adminLocked: false, lockedUntil: null,
  lastLoginAt: null, createdAt: '2026-10-31T10:00:00Z', version: 3, capabilities: ['TESTER'],
};
const me = () => ({ status: 200, body: adminSession });

describe('administration screens', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists users and passes filters to the server', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/users\\?.*': () => ({ status: 200, body: { items: [alice], page: 0, size: 20, total: 1 } }),
    });
    renderAt('/admin/users');
    const table = await screen.findByRole('table', { name: 'Users' });
    expect(await within(table).findByRole('link', { name: 'alice' })).toBeInTheDocument();
    expect(within(table).getByText('Tester')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Search'), 'ali');
    await waitFor(() => expect(calls.some((c) => c.url.includes('q=ali'))).toBe(true));
    expect(calls.every((c) => !c.url.includes('neverLoggedIn=false'))).toBe(true);
  });

  it('creates a user with capabilities and shows the temporary password once', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/users\\?.*': () => ({ status: 200, body: { items: [], page: 0, size: 20, total: 0 } }),
      'GET /api/v1/auth/password/reset-available': () => ({ status: 200, body: { available: false } }),
      'POST /api/v1/admin/users': () => ({ status: 201, body: { user: { ...alice, username: 'bob' }, temporaryPassword: 'Tmp-Password-1234567' } }),
    });
    renderAt('/admin/users');
    await userEvent.click(await screen.findByRole('button', { name: 'New user' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Username'), 'bob');
    await userEvent.type(within(dialog).getByLabelText('E-mail'), 'bob@example.test');
    await userEvent.type(within(dialog).getByLabelText('Display name'), 'Bob');
    await userEvent.click(within(dialog).getByLabelText('Developer (DEVELOPER_ACCESS)'));
    expect(within(dialog).getByLabelText(/e-mail is not configured/)).toBeDisabled();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Create user' }));
    expect(await within(dialog).findByLabelText('Temporary password')).toHaveTextContent('Tmp-Password-1234567');
    const post = calls.find((c) => c.method === 'POST');
    expect(post?.body).toMatchObject({ username: 'bob', capabilities: ['DEVELOPER'], credentialDelivery: 'TEMPORARY_PASSWORD', role: 'USER' });
  });

  it('saves details with If-Match and requires a reason to revoke a capability', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/users/u1': () => ({ status: 200, body: alice, headers: { ETag: '"3"' } }),
      'GET /api/v1/admin/users/u1/activity': () => ({ status: 200, body: { userId: 'u1', sections: [{ key: 'logins', label: 'Sign-ins', items: [] }] } }),
      'PATCH /api/v1/admin/users/u1': () => ({ status: 200, body: { ...alice, displayName: 'Alice B', version: 4 }, headers: { ETag: '"4"' } }),
      'DELETE /api/v1/admin/users/u1/capabilities/TESTER': () => ({ status: 200, body: { changed: true } }),
    });
    renderAt('/admin/users/u1');
    const name = await screen.findByLabelText('Display name');
    await userEvent.clear(name);
    await userEvent.type(name, 'Alice B');
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
    const patch = calls.find((c) => c.method === 'PATCH');
    expect(patch?.headers.get('If-Match')).toBe('"3"');
    expect(patch?.body).toMatchObject({ displayName: 'Alice B' });

    await userEvent.click(screen.getByLabelText('Tester (TESTER_ACCESS)'));
    const dialog = await screen.findByRole('dialog');
    const revoke = within(dialog).getByRole('button', { name: 'Revoke' });
    expect(revoke).toBeDisabled();
    await userEvent.type(within(dialog).getByLabelText(/Reason/), 'Left the QA team');
    await userEvent.click(revoke);
    await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
    expect(calls.find((c) => c.method === 'DELETE')?.body).toEqual({ reason: 'Left the QA team' });
  });

  it('keeps ordinary users out of the admin screens and hides the admin menu', async () => {
    stubApi({
      'GET /api/v1/auth/me': () => ({ status: 200, body: { state: 'FULL', user: { ...adminSession.user, role: 'USER', displayName: 'Plain User' } } }),
      'GET /api/v1/me/access': () => ({ status: 200, body: { capabilities: [{ key: 'TESTER', permissionFlag: 'TESTER_ACCESS', label: 'Tester' }], operations: [] } }),
      'GET /api/v1/system/info': () => ({ status: 200, body: { product: 'AI-SEP', version: '0.1.0' } }),
    });
    renderAt('/admin/users');
    expect(await screen.findByRole('heading', { name: 'Welcome, Plain User' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Users' })).not.toBeInTheDocument();
    expect(await screen.findByText('Tester')).toBeInTheDocument();
  });

  it('changes the two-step verification rule', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/security/mfa-enforcement': () => ({ status: 200, body: { enforcement: 'NONE' } }),
      'PUT /api/v1/admin/security/mfa-enforcement': (c) => ({ status: 200, body: c.body }),
    });
    renderAt('/admin/security');
    await userEvent.click(await screen.findByLabelText('Required for administrators'));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')?.body).toEqual({ enforcement: 'ADMINS' }));
    expect(screen.getByLabelText('Required for administrators')).toBeChecked();
  });
});
