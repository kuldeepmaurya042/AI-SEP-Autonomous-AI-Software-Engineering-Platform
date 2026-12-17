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


const finishedRun = {
  id: 'r1', projectId: 'p1', jobId: 'j1', kind: 'BUILD', commands: ['mvn -B verify'], sourceAccess: 'READ_WRITE', network: 'NONE',
  status: 'FINISHED', outcome: 'EXITED', exitCode: 0, startedAt: '2026-10-31T10:00:00Z', finishedAt: '2026-10-31T10:01:00Z',
  durationMs: 61500, peakMemoryBytes: 1000, detail: 'Exited with code 0', createdAt: '2026-10-31T10:00:00Z', evidence: [],
};

describe('manual runs', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('retries a run whose job failed as a new attempt, with an idempotency key (ERR-13)', async () => {
    const hostError = { ...finishedRun, outcome: 'INFRASTRUCTURE_ERROR', exitCode: null, detail: 'Execution host error' };
    const timedOut = { ...finishedRun, id: 'r3', jobId: 'j3', outcome: 'TIMED_OUT', exitCode: null, detail: 'Timed out after 20 min' };
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINED',
        settings: { targetScope: [], buildCommands: ['mvn -B verify'], testCommands: [], cycleLimit: 5, version: 2 },
        allowedOperations: [...ownerOps, 'SOURCE_READ', 'BUILD_RUN'] }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [hostError, timedOut, { ...finishedRun, id: 'r0', jobId: 'j0' }] }),
      'POST /api/v1/jobs/j1/retry': () => ({ status: 202, body: { id: 'j9', status: 'QUEUED' } }),
    });
    renderAt('/projects/p1/development');
    expect(await screen.findByText('Execution host error')).toBeInTheDocument();
    expect(screen.getByText('Timed out')).toBeInTheDocument();
    // Only the failed run offers a retry; an exit code or a timeout is a result, not a failure (ERR-08).
    expect(screen.getAllByRole('button', { name: 'Retry' })).toHaveLength(1);
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url === '/api/v1/jobs/j1/retry')).toBe(true));
    const retry = calls.find((c) => c.url === '/api/v1/jobs/j1/retry');
    expect(retry?.headers.get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('starts a build with an idempotency key and shows the result with its evidence', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINED',
        settings: { targetScope: [], buildCommands: ['mvn -B verify'], testCommands: [], cycleLimit: 5, version: 2 },
        allowedOperations: [...ownerOps, 'SOURCE_READ', 'BUILD_RUN'] }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [finishedRun] }),
      'POST /api/v1/projects/p1/builds': () => ({ status: 202, body: { runId: 'r2', jobId: 'j2' } }),
      'GET /api/v1/runs/r1': () => ({ status: 200, body: { ...finishedRun, evidence: [{ runId: 'r1', kind: 'LOG', name: 'output.log',
        storagePath: 'x', sha256: 'f'.repeat(64), sizeBytes: 12, createdAt: '2026-10-31T10:01:00Z' }] } }),
      'GET /api/v1/runs/r1/log': () => ({ status: 200, body: 'BUILD SUCCESS' }),
    });
    renderAt('/projects/p1/development');
    expect(await screen.findByText('Finished (exit 0)')).toBeInTheDocument();
    expect(screen.getByText('61.5 s')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Run build' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.headers.get('Idempotency-Key')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: 'Output' }));
    expect(await screen.findByLabelText('Output text')).toHaveTextContent('BUILD SUCCESS');
    expect(await screen.findByText(/SHA-256 f{64}/)).toBeInTheDocument();
  });

  it('offers no run button without the matching capability', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINED', allowedOperations: [...ownerOps, 'TEST_READ'] }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [] }),
    });
    renderAt('/projects/p1/testing');
    expect(await screen.findByText('No runs yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Run tests' })).not.toBeInTheDocument();
  });

  it('streams the output of a running build live from the project event stream (FR-EXE-011)', async () => {
    const sources: { url: string; onmessage: ((m: { data: string }) => void) | null; onopen: (() => void) | null }[] = [];
    class StreamStub {
      url: string;
      onopen: (() => void) | null = null;
      onerror: (() => void) | null = null;
      onmessage: ((m: { data: string }) => void) | null = null;
      constructor(url: string) {
        this.url = url;
        sources.push(this);
        setTimeout(() => this.onopen?.(), 0);
      }
      addEventListener() {}
      removeEventListener() {}
      close() {}
    }
    vi.stubGlobal('EventSource', StreamStub);
    const running = { ...finishedRun, id: 'r3', jobId: 'j3', status: 'RUNNING', outcome: null, exitCode: null, finishedAt: null, durationMs: null };
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINED',
        settings: { targetScope: [], buildCommands: ['mvn -B verify'], testCommands: [], cycleLimit: 5, version: 2 },
        allowedOperations: [...ownerOps, 'SOURCE_READ', 'BUILD_RUN'] }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [running] }),
    });
    renderAt('/projects/p1/development');
    await userEvent.click(await screen.findByRole('button', { name: 'Live output' }));
    expect(await screen.findByText('Waiting for output…')).toBeInTheDocument();
    const stream = sources.find((x) => x.url === '/api/v1/projects/p1/events/stream')!;
    const emit = (jobId: string, type: string, line: string) =>
      stream.onmessage?.({ data: JSON.stringify({ id: 1, jobId, projectId: 'p1', type, payload: { line }, createdAt: '' }) });
    emit('j3', 'output', '[INFO] Compiling 12 files');
    emit('other', 'output', 'not this run');
    emit('j3', 'job.started', 'ignored');
    emit('j3', 'output', '[INFO] BUILD SUCCESS');
    const out = await screen.findByLabelText('Live output text');
    await waitFor(() => expect(out).toHaveTextContent('[INFO] Compiling 12 files [INFO] BUILD SUCCESS'));
    expect(out).not.toHaveTextContent('not this run');
    expect(screen.getByText('Streaming…')).toBeInTheDocument();
  });
});
