import { render, screen, waitFor } from '@testing-library/react';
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
const me = () => ({ status: 200, body: adminSession });
const status = (configured: boolean) => () => ({ status: 200, body: {
  provider: 'anthropic', configured, endpointHost: 'api.anthropic.com',
  capabilities: { streaming: true, strictTools: true, promptCaching: true }, requestsPerMinute: 50, outputTokensPerMinute: 40000, maxRetries: 4,
} });
const model = { modelId: 'vendor-model-9', displayName: 'Vendor Model 9', contextWindow: 300000, maxOutputTokens: 32000, active: true,
  validatedAt: '2026-11-02T08:00:00Z', validationDetail: 'Confirmed', createdAt: '2026-11-02T08:00:00Z', updatedAt: '2026-11-02T08:00:00Z' };
const version1 = { versionNo: 1, systemPrompt: 'You are the Architect.', allowedTools: ['read_requirements', 'submit_architecture'], modelId: null,
  maxSteps: 60, maxOutputTokens: 16000, turnTimeoutSeconds: 600, notes: 'Seeded version 1', createdAt: '2026-11-02T08:00:00Z', active: true };

describe('AI administration', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('warns when no key is configured and approves a model after checking it with the provider', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/ai/status': status(false),
      'GET /api/v1/admin/ai/models': () => ({ status: 200, body: [] }),
      'POST /api/v1/admin/ai/models/check': () => ({ status: 200, body: { valid: true, modelId: 'vendor-model-9', displayName: 'Vendor Model 9',
        contextWindow: 300000, maxOutputTokens: 32000, detail: 'Confirmed by the provider.' } }),
      'POST /api/v1/admin/ai/models': () => ({ status: 201, body: model }),
    });
    renderAt('/admin/ai');
    expect(await screen.findByText(/No Anthropic API key is configured/)).toBeInTheDocument();
    expect(await screen.findByText('No models approved yet.')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Model identifier'), 'vendor-model-9');
    await userEvent.click(screen.getByRole('button', { name: 'Check with provider' }));
    expect(await screen.findByText(/context 300000 tokens, output up to 32000 tokens/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url === '/api/v1/admin/ai/models')).toBe(true));
    expect(calls.find((c) => c.method === 'POST' && c.url === '/api/v1/admin/ai/models')!.body).toMatchObject({ modelId: 'vendor-model-9', validate: true });
  });

  it('creates a new agent definition version with a model and activates it', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/ai/status': status(true),
      'GET /api/v1/admin/ai/models': () => ({ status: 200, body: [model] }),
      'GET /api/v1/admin/ai/agents': () => ({ status: 200, body: [{ role: 'ARCHITECT', displayName: 'Architect', activeVersion: 1, modelId: null, updatedAt: '2026-11-02T08:00:00Z' }] }),
      'GET /api/v1/admin/ai/agents/ARCHITECT/versions': () => ({ status: 200, body: [version1] }),
      'POST /api/v1/admin/ai/agents/ARCHITECT/versions': () => ({ status: 201, body: { role: 'ARCHITECT', versionNo: 2 } }),
    });
    renderAt('/admin/ai');
    await userEvent.click(await screen.findByRole('tab', { name: 'Agents' }));
    expect(await screen.findByText('No model')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Versions of Architect' }));
    await userEvent.click(await screen.findByRole('button', { name: 'New version' }));
    await userEvent.click(screen.getByLabelText('Model'));
    await userEvent.click(await screen.findByRole('option', { name: 'vendor-model-9' }));
    await userEvent.type(screen.getByLabelText('Notes'), 'assign model');
    await userEvent.click(screen.getByRole('button', { name: 'Save version' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({
      systemPrompt: 'You are the Architect.', allowedTools: ['read_requirements', 'submit_architecture'], modelId: 'vendor-model-9',
      maxSteps: 60, maxOutputTokens: 16000, turnTimeoutSeconds: 600, notes: 'assign model', activate: true,
    });
  });

  it('shows budgets with spend against the limit and usage totals with an export link', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/admin/ai/status': status(true),
      'GET /api/v1/admin/ai/models': () => ({ status: 200, body: [model] }),
      'GET /api/v1/admin/ai/budgets': () => ({ status: 200, body: [{ scope: 'USER', subjectId: 'u1', subjectName: 'Alice (alice)',
        monthlyLimit: 10, warnPercent: 80, spent: 9, reserved: 0.5, period: '2026-11' }] }),
      'GET /api/v1/admin/users\\?.*': () => ({ status: 200, body: { items: [], page: 0, size: 20, total: 0 } }),
      'GET /api/v1/admin/ai/usage\\?.*': () => ({ status: 200, body: [{ key: 'DEVELOPER', label: 'DEVELOPER', calls: 3, inputTokens: 75,
        outputTokens: 45, cacheWriteTokens: 30, cacheReadTokens: 15, cost: 0.001017 }] }),
    });
    renderAt('/admin/ai');
    await userEvent.click(await screen.findByRole('tab', { name: 'Budgets' }));
    expect(await screen.findByText('User: Alice (alice)')).toBeInTheDocument();
    expect(screen.getByText('90%')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: 'Usage' }));
    await userEvent.click(await screen.findByLabelText('Group by'));
    await userEvent.click(await screen.findByRole('option', { name: 'Agent' }));
    expect(await screen.findByText('Developer')).toBeInTheDocument();
    expect(screen.getByText('0.001017')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Export CSV' })).toHaveAttribute('href', '/api/v1/admin/ai/usage/export?');
  });
});
