import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { act } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../app/App';

type Call = { method: string; url: string; body: unknown; headers: Headers };
type Handler = (call: Call) => { status: number; body?: unknown; headers?: Record<string, string> };

function stubApi(routes: Record<string, Handler>) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    const call = { method, url, body: typeof init?.body === 'string' ? JSON.parse(init.body) : init?.body, headers: new Headers(init?.headers) };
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




class FakeEventSource {
  static last: FakeEventSource | null = null;
  url: string;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onmessage: ((m: { data: string }) => void) | null = null;
  constructor(url: string) {
    this.url = url;
    if (url.includes('/projects/')) FakeEventSource.last = this;
    setTimeout(() => this.onopen?.(), 0);
  }
  emit(event: unknown) {
    this.onmessage?.({ data: JSON.stringify(event) });
  }
  addEventListener() {}
  removeEventListener() {}
  close() {}
}

const running = { id: 's1', projectId: 'p1', role: 'DEVELOPER', definitionVersion: 2, modelId: 'vendor-model-9', requestedBy: 'u1',
  jobId: 'j1', goal: 'Implement registration', status: 'RUNNING', stepCount: 1, contentScopes: ['REQ_DOCS'], detail: null,
  createdAt: '2026-11-04T10:00:00Z', updatedAt: '2026-11-04T10:00:00Z', finishedAt: null };
const withOps = (ops: string[]) => () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: [...ownerOps, ...ops] }), headers: { ETag: '"4"' } });

async function expectAccessible(container: HTMLElement) {
  const result = await axe.run(container, {
    runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] },
    rules: { 'color-contrast': { enabled: false } },
  });
  expect(result.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
}

describe('Activity section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists sessions, shows live output from the event stream and starts an agent the user may run', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withOps(['AGENT_SESSION_READ', 'DEVELOPER_RUN']),
      'GET /api/v1/projects/p1/agent-sessions': () => ({ status: 200, body: [running] }),
      'POST /api/v1/projects/p1/agents/DEVELOPER/sessions': () => ({ status: 202, body: { sessionId: 's2', jobId: 'j2' } }),
    });
    renderAt('/projects/p1/activity');
    expect(await screen.findByText('Implement registration')).toBeInTheDocument();
    expect(screen.getByText('Running')).toBeInTheDocument();
    expect(FakeEventSource.last!.url).toBe('/api/v1/projects/p1/events/stream');
    expect(await screen.findByText('Live')).toBeInTheDocument();
    act(() => FakeEventSource.last!.emit({ id: 5, jobId: 'j1', projectId: 'p1', type: 'agent.text', payload: { sessionId: 's1', text: 'Reading the requirements' }, createdAt: '2026-11-04T10:00:01Z' }));
    expect(await screen.findByTestId('live-s1')).toHaveTextContent('Reading the requirements');

    await userEvent.click(screen.getByRole('button', { name: 'Start agent' }));
    await userEvent.type(screen.getByLabelText('Task'), 'Add a login page');
    await userEvent.click(screen.getByRole('button', { name: 'Start' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toEqual({ goal: 'Add a login page' });
    expect(post.headers.get('Idempotency-Key')).toBeTruthy();
  });

  it('shows the conversation without raw HTML, refused tool calls, and cancels a running session', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withOps(['AGENT_SESSION_READ', 'DEVELOPER_RUN']),
      'GET /api/v1/projects/p1/agent-sessions': () => ({ status: 200, body: [running] }),
      'GET /api/v1/agent-sessions/s1': () => ({ status: 200, body: running }),
      'GET /api/v1/agent-sessions/s1/messages': () => ({ status: 200, body: [
        { seq: 1, role: 'USER', content: [{ type: 'text', text: 'Begin.' }], createdAt: '2026-11-04T10:00:00Z' },
        { seq: 2, role: 'ASSISTANT', content: [{ type: 'text', text: '**Plan** <img src=x onerror=alert(1)>' },
          { type: 'tool_call', id: 't1', name: 'delete_file', input: { path: '/' } }], createdAt: '2026-11-04T10:00:01Z' },
      ] }),
      'GET /api/v1/agent-sessions/s1/tool-calls': () => ({ status: 200, body: [{ toolCallId: 't1', toolKey: 'delete_file', input: { path: '/' },
        decision: 'DENIED', denyReason: 'TOOL_NOT_OFFERED', result: 'Refused', error: true, childJobId: null,
        createdAt: '2026-11-04T10:00:01Z', finishedAt: '2026-11-04T10:00:01Z' }] }),
      'POST /api/v1/agent-sessions/s1/cancel': () => ({ status: 200, body: { ...running, status: 'RUNNING' } }),
    });
    renderAt('/projects/p1/activity');
    await userEvent.click(await screen.findByRole('button', { name: 'Implement registration' }));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('Plan')).toBeInTheDocument();
    expect(dialog.querySelector('img')).toBeNull();
    expect(within(dialog).getByText('Refused: TOOL_NOT_OFFERED')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancel session' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url === '/api/v1/agent-sessions/s1/cancel')).toBe(true));
  });

  it('resumes a session paused by an AI provider outage through its job (NFR-REL-02)', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const paused = { ...running, status: 'PAUSED_PROVIDER',
      detail: 'The AI provider is unavailable (OVERLOADED) after retries with backoff. Resume the session when the provider is back.' };
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withOps(['AGENT_SESSION_READ', 'DEVELOPER_RUN']),
      'GET /api/v1/projects/p1/agent-sessions': () => ({ status: 200, body: [paused] }),
      'GET /api/v1/agent-sessions/s1': () => ({ status: 200, body: paused }),
      'GET /api/v1/agent-sessions/s1/messages': () => ({ status: 200, body: [] }),
      'GET /api/v1/agent-sessions/s1/tool-calls': () => ({ status: 200, body: [] }),
      'POST /api/v1/jobs/j1/resume': () => ({ status: 202, body: { id: 'j1', status: 'QUEUED' } }),
    });
    renderAt('/projects/p1/activity');
    await userEvent.click(await screen.findByRole('button', { name: 'Implement registration' }));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(/Resume the session when the provider is back/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Cancel session' })).toBeNull();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Resume session' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url === '/api/v1/jobs/j1/resume')).toBe(true));
  });

  it('explains why no agent can be started', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: [...ownerOps, 'AGENT_SESSION_READ'],
        unavailableOperations: { ARCHITECTURE_RUN: 'Needs the Architect capability, which an administrator grants.',
          DEVELOPER_RUN: "Needs the project's cloud AI opt-in for source code." } }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/agent-sessions': () => ({ status: 200, body: [] }),
    });
    const { container } = renderAt('/projects/p1/activity');
    expect(await screen.findByText('No agent sessions yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Start agent' })).toBeNull();
    const why = screen.getByRole('list', { name: 'Agents you cannot start' });
    expect(within(why).getByText(/Architect: Needs the Architect capability/)).toBeInTheDocument();
    expect(within(why).getByText(/Developer: Needs the project's cloud AI opt-in for source code/)).toBeInTheDocument();
    await expectAccessible(container);
  });
});
