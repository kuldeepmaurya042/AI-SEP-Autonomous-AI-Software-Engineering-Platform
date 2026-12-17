import { render, screen } from '@testing-library/react';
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

const limits = {
  key: 'limits', title: 'Concurrency limits', description: 'How many jobs run at once.', version: 3, updatedAt: null, updatedBy: null,
  fields: [
    { name: 'builds', label: 'Builds', type: 'INTEGER', value: 4, defaultValue: 4, overridden: false, secretSet: false, min: 1, max: 200,
      unit: 'at a time', help: 'Sandbox build runs.', options: [] },
    { name: 'scans', label: 'Security scans', type: 'INTEGER', value: 3, defaultValue: 2, overridden: true, secretSet: false, min: 1, max: 200,
      unit: 'at a time', help: 'Security scan runs.', options: [] },
  ],
};
const smtp = {
  key: 'smtp', title: 'E-mail (SMTP)', description: 'Mail server.', version: 1, updatedAt: null, updatedBy: null,
  fields: [
    { name: 'enabled', label: 'Send e-mail', type: 'BOOLEAN', value: true, defaultValue: false, overridden: true, secretSet: false, min: null,
      max: null, unit: null, help: 'On or off.', options: [] },
    { name: 'security', label: 'Connection security', type: 'CHOICE', value: 'STARTTLS', defaultValue: 'STARTTLS', overridden: false,
      secretSet: false, min: null, max: null, unit: null, help: 'TLS mode.', options: ['STARTTLS', 'SMTPS', 'NONE'] },
    { name: 'password', label: 'Password', type: 'SECRET', value: null, defaultValue: null, overridden: true, secretSet: true, min: 0,
      max: 4096, unit: null, help: 'Stored encrypted.', options: [] },
  ],
};

describe('runtime settings', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows defaults and changes, saves only changed values with the version, accessibly', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/settings': () => ({ status: 200, body: [limits, smtp] }),
      'PUT /api/v1/admin/settings/limits': (c) => ({ status: 200, body: { ...limits, version: 4,
        fields: [{ ...limits.fields[0], value: (c.body as { values: { builds: number } }).values.builds, overridden: true },
          { ...limits.fields[1], value: 2, overridden: false }] } }),
    });
    const { container } = renderAt('/admin/settings');
    const builds = await screen.findByLabelText('Builds (at a time)');
    expect(builds).toHaveValue(4);
    expect(screen.getAllByText('Default').length).toBeGreaterThan(0);
    expect(screen.getByText('Stored')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toHaveValue('');
    await userEvent.clear(builds);
    await userEvent.type(builds, '6');
    await userEvent.click(screen.getByRole('button', { name: 'Use default (2)' }));
    await userEvent.click(screen.getByRole('button', { name: 'Save Concurrency limits' }));
    expect(await screen.findByText('Saved (version 4).')).toBeInTheDocument();
    const put = calls.find((c) => c.method === 'PUT');
    expect(put?.body).toEqual({ version: 3, values: { builds: 6, scans: null } });
    await expectAccessible(container);
  });

  it('reports a version conflict from the server', async () => {
    stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/settings': () => ({ status: 200, body: [limits] }),
      'PUT /api/v1/admin/settings/limits': () => ({ status: 409, body: { status: 409, code: 'STALE_VERSION',
        detail: 'Concurrency limits was changed by someone else (now version 5). Reload and try again.' } }),
    });
    renderAt('/admin/settings');
    const builds = await screen.findByLabelText('Builds (at a time)');
    await userEvent.clear(builds);
    await userEvent.type(builds, '5');
    await userEvent.click(screen.getByRole('button', { name: 'Save Concurrency limits' }));
    expect(await screen.findByText(/now version 5/)).toBeInTheDocument();
  });

  it('tests an integration and shows it verified only after a successful test, accessibly', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/integrations': () => ({ status: 200, body: [
        { name: 'smtp', title: 'E-mail (SMTP)', configured: true, lastCheck: null },
        { name: 'clamav', title: 'Malware scanner (ClamAV)', configured: true,
          lastCheck: { status: 'FAILED', detail: 'ConnectException: Connection refused', elapsedMillis: 3, checkedAt: '2026-11-13T09:00:00Z', checkedBy: 'a1' } },
      ] }),
      'POST /api/v1/admin/integrations/smtp/test': () => ({ status: 200, body: { name: 'smtp', title: 'E-mail (SMTP)', configured: true,
        lastCheck: { status: 'OK', detail: 'Connected to mail:587 (STARTTLS)', elapsedMillis: 41, checkedAt: '2026-11-13T10:00:00Z', checkedBy: 'a1' } } }),
    });
    const { container } = renderAt('/admin/integrations');
    expect(await screen.findByText('Never tested: not verified')).toBeInTheDocument();
    expect(screen.getByText('Failed')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Test connection to E-mail (SMTP)' }));
    expect(await screen.findByText('Verified')).toBeInTheDocument();
    expect(screen.getByText('Connected to mail:587 (STARTTLS)')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/smtp/test'))).toBe(true);
    await expectAccessible(container);
  });

  it('re-encrypts credentials still on an older key', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me(admin),
      'GET /api/v1/notifications/unread-count': () => ({ status: 200, body: { unreadCount: 0 } }),
      'GET /api/v1/admin/security/mfa-enforcement': () => ({ status: 200, body: { enforcement: 'NONE' } }),
      'GET /api/v1/admin/security/sonarqube': () => ({ status: 200, body: { configured: false, baseUrl: null, tokenHint: null } }),
      'GET /api/v1/admin/security/key-rotation': () => ({ status: 200, body: { currentKeyVersion: 2, onOlderKey: 3,
        stores: [{ name: 'user_mfa (two-step verification secrets)', total: 5, onOlderKey: 3 }] } }),
      'POST /api/v1/admin/security/key-rotation': () => ({ status: 200, body: { currentKeyVersion: 2, onOlderKey: 0,
        stores: [{ name: 'user_mfa (two-step verification secrets)', total: 5, onOlderKey: 0 }] } }),
    });
    const { container } = renderAt('/admin/security');
    expect(await screen.findByText(/3 stored credential\(s\) still use an older key/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Re-encrypt with v2' }));
    expect(await screen.findByText(/Every stored credential uses it/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Re-encrypt with v2' })).toBeDisabled();
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/key-rotation'))).toBe(true);
    await expectAccessible(container);
  });

  it('shows the licence with the configured owner to anyone, without rendering HTML from the licence list', async () => {
    stubApi({
      'GET /api/v1/auth/me': () => ({ status: 401, body: { status: 401, code: 'UNAUTHENTICATED' } }),
      'GET /api/v1/system/about': () => ({ status: 200, body: { product: 'AI-SEP', version: '0.1.0', legalOwner: 'Example Systems Ltd.',
        licence: 'Copyright (c) 2026 Example Systems Ltd. All rights reserved.',
        thirdPartyLicences: '# Third-party licences\n\n| Component | Licence |\n|---|---|\n| a | MIT |\n\n<img src=x onerror="alert(1)">' } }),
    });
    const { container } = renderAt('/about');
    expect(await screen.findByText('Version 0.1.0 · Licensed by Example Systems Ltd.')).toBeInTheDocument();
    expect(screen.getByText(/Copyright \(c\) 2026 Example Systems Ltd\./)).toBeInTheDocument();
    expect(container.querySelector('img')).toBeNull();
    await expectAccessible(container);
  });
});
