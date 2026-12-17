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
    const call = { method, url, body: init?.body instanceof FormData ? Object.fromEntries(init.body.entries()) : init?.body ? JSON.parse(String(init.body)) : undefined, headers: new Headers(init?.headers) };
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

const session = {
  state: 'FULL',
  user: { id: 'a1', username: 'root', displayName: 'Root Admin', role: 'ADMIN', mfaEnabled: true },
};
const template = (id: string, extra: Record<string, unknown> = {}) => ({ id, documentType: null, format: 'DOCX', versionNo: 1,
  sha256: 'x', sizeBytes: 100, status: 'ACTIVE', note: 'Default template shipped with AI-SEP', uploadedBy: null,
  createdAt: '2026-11-11T10:00:00Z', ...extra });

describe('document templates', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('uploads a template, shows the server refusal, and activates a version', async () => {
    let uploads = 0;
    const calls = stubApi({
      'GET /api/v1/auth/me': () => ({ status: 200, body: session }),
      'GET /api/v1/admin/document-templates': () => ({ status: 200, body: [template('t1'),
        template('t2', { documentType: 'SRS', versionNo: 2, status: 'INACTIVE', note: 'ACME' })] }),
      'POST /api/v1/admin/document-templates': () => (++uploads === 1
        ? { status: 400, body: { status: 400, code: 'TEMPLATE_INVALID', detail: 'The template cannot be used: The template has no paragraph containing {{body}}.' } }
        : { status: 201, body: template('t3', { status: 'INACTIVE', versionNo: 3 }) }),
      'POST /api/v1/admin/document-templates/t2/activate': () => ({ status: 200, body: template('t2', { documentType: 'SRS' }) }),
    });
    renderAt('/admin/document-templates');
    const table = await screen.findByRole('table', { name: 'Templates' });
    expect((await within(table).findAllByRole('link', { name: 'Preview' }))[0]).toHaveAttribute('href',
      '/api/v1/admin/document-templates/t1/preview');
    const file = new File(['x'], 'acme.docx');
    await userEvent.upload(screen.getByLabelText('Template file'), file);
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }));
    expect(await screen.findByText(/no paragraph containing \{\{body\}\}/)).toBeInTheDocument();
    await userEvent.upload(screen.getByLabelText('Template file'), file);
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }));
    expect(await screen.findByText(/Uploaded as version 3/)).toBeInTheDocument();
    expect((calls.filter((c) => c.method === 'POST')[1]?.body as Record<string, unknown>).format).toBe('DOCX');
    expect(within(table).queryByRole('button', { name: 'Deactivate' })).toBeNull();
    await userEvent.click(within(table).getByRole('button', { name: 'Activate' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/t2/activate'))).toBe(true));
  });
});
