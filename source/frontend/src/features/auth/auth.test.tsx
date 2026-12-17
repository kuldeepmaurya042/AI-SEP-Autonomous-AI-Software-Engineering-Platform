import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../app/App';

type Handler = (init: RequestInit | undefined) => { status: number; body?: unknown };

/** Routes fetch calls to per-endpoint handlers and records them. */
function stubApi(routes: Record<string, Handler>) {
  const calls: { key: string; body: unknown }[] = [];
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const key = `${(init?.method ?? 'GET').toUpperCase()} ${String(input)}`;
    calls.push({ key, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const handler = routes[key];
    if (!handler) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404 });
    const { status, body } = handler(init);
    return new Response(status === 204 ? null : JSON.stringify(body ?? {}), { status });
  });
  vi.stubGlobal('fetch', fetchMock);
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

const user = { id: 'u1', username: 'alice', displayName: 'Alice', role: 'USER', mfaEnabled: false };
const unauthenticated = () => ({ status: 401, body: { status: 401, code: 'NOT_AUTHENTICATED' } });

describe('authentication screens', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('sends a signed-out visitor to the sign-in page', async () => {
    stubApi({
      'GET /api/v1/auth/me': unauthenticated,
      'GET /api/v1/setup/status': () => ({ status: 200, body: { setupRequired: false } }),
      'GET /api/v1/auth/password/reset-available': () => ({ status: 200, body: { available: true } }),
    });
    renderAt('/');
    expect(await screen.findByRole('heading', { name: 'Sign in to AI-SEP' })).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: 'Forgot your password?' })).toBeInTheDocument();
  });

  it('sends a fresh installation to first-run setup', async () => {
    stubApi({
      'GET /api/v1/auth/me': unauthenticated,
      'GET /api/v1/setup/status': () => ({ status: 200, body: { setupRequired: true } }),
    });
    renderAt('/');
    expect(await screen.findByRole('heading', { name: 'Create the first administrator' })).toBeInTheDocument();
  });

  it('signs in and continues to the MFA step the server asks for', async () => {
    let signedIn = false;
    const calls = stubApi({
      'GET /api/v1/auth/me': () =>
        signedIn ? { status: 200, body: { state: 'MFA_PENDING', user } } : unauthenticated(),
      'GET /api/v1/setup/status': () => ({ status: 200, body: { setupRequired: false } }),
      'GET /api/v1/auth/password/reset-available': () => ({ status: 200, body: { available: false } }),
      'POST /api/v1/auth/login': () => {
        signedIn = true;
        return { status: 200, body: { state: 'MFA_PENDING', user } };
      },
    });
    renderAt('/login');
    await userEvent.type(await screen.findByLabelText(/Username or e-mail/), 'alice');
    await userEvent.type(screen.getByLabelText(/^Password/), 'correct horse battery');
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('heading', { name: 'Two-step verification' })).toBeInTheDocument();
    expect(calls.find((c) => c.key === 'POST /api/v1/auth/login')?.body).toEqual({
      username: 'alice',
      password: 'correct horse battery',
    });
    expect(screen.queryByRole('link', { name: 'Forgot your password?' })).not.toBeInTheDocument();
  });

  it('shows the server problem detail when sign-in fails', async () => {
    stubApi({
      'GET /api/v1/auth/password/reset-available': () => ({ status: 200, body: { available: false } }),
      'POST /api/v1/auth/login': () => ({
        status: 401,
        body: { status: 401, code: 'BAD_CREDENTIALS', detail: 'Invalid username or password.' },
      }),
    });
    renderAt('/login');
    await userEvent.type(await screen.findByLabelText(/Username or e-mail/), 'alice');
    await userEvent.type(screen.getByLabelText(/^Password/), 'wrong-password');
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid username or password.');
  });

  it('keeps a session that owes a password change on the change page', async () => {
    stubApi({ 'GET /api/v1/auth/me': () => ({ status: 200, body: { state: 'PASSWORD_CHANGE_REQUIRED', user } }) });
    renderAt('/');
    expect(await screen.findByRole('heading', { name: 'Change your password' })).toBeInTheDocument();
  });

  it('enrols MFA and shows the recovery codes once', async () => {
    let state = 'MFA_ENROLMENT_REQUIRED';
    stubApi({
      'GET /api/v1/auth/me': () => ({ status: 200, body: { state, user } }),
      'POST /api/v1/auth/mfa/enrol/start': () => ({
        status: 200,
        body: { secret: 'JBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/AI-SEP:alice?secret=JBSWY3DPEHPK3PXP' },
      }),
      'POST /api/v1/auth/mfa/enrol/confirm': () => {
        state = 'FULL';
        return { status: 200, body: { state: 'FULL', recoveryCodes: ['aaaa-bbbb', 'cccc-dddd'] } };
      },
    });
    renderAt('/');
    expect(await screen.findByText('JBSWY3DPEHPK3PXP')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('6-digit code'), '123456');
    await userEvent.click(screen.getByRole('button', { name: 'Turn on' }));
    const codes = await screen.findByRole('list', { name: 'Recovery codes' });
    expect(codes).toHaveTextContent('aaaa-bbbb');
    expect(codes).toHaveTextContent('cccc-dddd');
  });

  it('signs out from the top bar', async () => {
    let signedIn = true;
    const calls = stubApi({
      'GET /api/v1/auth/me': () => (signedIn ? { status: 200, body: { state: 'FULL', user } } : unauthenticated()),
      'GET /api/v1/system/info': () => ({ status: 200, body: { product: 'AI-SEP', version: '0.1.0' } }),
      'GET /api/v1/setup/status': () => ({ status: 200, body: { setupRequired: false } }),
      'GET /api/v1/auth/password/reset-available': () => ({ status: 200, body: { available: false } }),
      'POST /api/v1/auth/logout': () => {
        signedIn = false;
        return { status: 204 };
      },
    });
    renderAt('/');
    expect(await screen.findByRole('heading', { name: 'Welcome, Alice' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    await waitFor(() => expect(calls.some((c) => c.key === 'POST /api/v1/auth/logout')).toBe(true));
    expect(await screen.findByRole('heading', { name: 'Sign in to AI-SEP' })).toBeInTheDocument();
  });
});
