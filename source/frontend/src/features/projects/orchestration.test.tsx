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


const task = (key: string, stage: string, status: string, deps: string[] = []) => ({
  key, kind: 'WORK', title: `Work for ${stage}`, description: 'd', stage, capability: 'ARCHITECT', status, requirementKeys: ['FR-001'],
  dependsOn: deps, sessionId: null, jobId: null, attempts: 0, result: null, cycle: 0, createdAt: '2026-11-06T10:00:00Z',
  startedAt: null, finishedAt: null,
});
const planView = {
  plan: { version: 1, goal: 'Registration', summary: 'Design, then build', proposedBy: 'u1', agentSessionId: 's1', createdAt: '2026-11-06T10:00:00Z' },
  tasks: [task('T-1', 'ARCHITECTURE', 'DONE'), task('T-2', 'DEVELOPMENT', 'PENDING', ['T-1'])],
};
const stages = (statuses: Record<string, string>) => ['ARCHITECTURE', 'DEVELOPMENT', 'TESTING', 'SECURITY_REVIEW', 'DOCUMENTATION']
  .map((s) => ({ stage: s, status: statuses[s] ?? 'PENDING', reason: null, updatedAt: '2026-11-06T10:00:00Z' }));
const orchestrationOps = [...ownerOps, 'PLAN_READ', 'PLAN_CREATE', 'EXECUTION_CONTROL'];
const baselined = (ops = orchestrationOps) => () => ({ status: 200, body: project({ state: 'BASELINED', allowedOperations: ops,
  settings: { targetScope: ['ARCHITECTURE', 'DEVELOPMENT'], buildCommands: [], testCommands: [], cycleLimit: 3, version: 2 } }),
  headers: { ETag: '"4"' } });

describe('orchestration', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the plan, runs the pre-flight check and starts execution', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': baselined(),
      'GET /api/v1/projects/p1/plan': () => ({ status: 200, body: planView }),
      'GET /api/v1/projects/p1/execution': () => ({ status: 200, body: { state: null, stages: [] } }),
      'GET /api/v1/projects/p1/implementation-plan': () => ({ status: 204 }),
      'GET /api/v1/projects/p1/preflight': () => ({ status: 200, body: { projectId: 'p1', userId: 'u1', canStart: true, blocker: null,
        stages: [
          { stage: 'ARCHITECTURE', inScope: true, status: 'AVAILABLE', reason: null },
          { stage: 'DEVELOPMENT', inScope: true, status: 'UNAVAILABLE_CAPABILITY', reason: 'You do not hold the DEVELOPER capability.' },
          { stage: 'TESTING', inScope: false, status: 'NOT_IN_SCOPE', reason: 'Outside the target scope; it will be recorded as not performed.' },
        ] } }),
      'POST /api/v1/projects/p1/preflight/confirm': () => ({ status: 200, body: { projectId: 'p1', userId: 'u1', canStart: true, blocker: null, stages: [] } }),
    });
    renderAt('/projects/p1');
    expect(await screen.findByText('Plan v1: Registration')).toBeInTheDocument();
    const table = screen.getByRole('table', { name: 'Plan tasks' });
    expect(table).toHaveTextContent('T-2');
    expect(table).toHaveTextContent('T-1');
    await userEvent.click(screen.getByRole('button', { name: 'Run the pre-flight check' }));
    const list = await screen.findByRole('list', { name: 'Pre-flight check' });
    expect(list).toHaveTextContent('Development — Capability missing');
    expect(list).toHaveTextContent('You do not hold the DEVELOPER capability.');
    expect(list).toHaveTextContent('Testing — Not in scope');
    await userEvent.click(screen.getByRole('button', { name: 'Confirm and start' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/preflight/confirm'))).toBe(true));
  });

  it('asks the Orchestrator for a plan with an idempotency key', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': baselined(),
      'GET /api/v1/projects/p1/plan': () => ({ status: 200, body: { plan: null, tasks: [] } }),
      'GET /api/v1/projects/p1/execution': () => ({ status: 200, body: { state: null, stages: [] } }),
      'GET /api/v1/projects/p1/implementation-plan': () => ({ status: 204 }),
      'POST /api/v1/projects/p1/plans': () => ({ status: 202, body: { sessionId: 's1', jobId: 'j1' } }),
    });
    renderAt('/projects/p1');
    expect(await screen.findByText('No plan yet.')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('What should the plan achieve?'), 'Build the registration');
    await userEvent.click(screen.getByRole('button', { name: 'Ask the Orchestrator for a plan' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/plans'))).toBe(true));
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toEqual({ goal: 'Build the registration' });
    expect(post.headers.get('Idempotency-Key')).toBeTruthy();
    expect(await screen.findByText(/The Orchestrator is planning/)).toBeInTheDocument();
  });

  it('shows why execution paused and lets a controller resume', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': baselined(),
      'GET /api/v1/projects/p1/plan': () => ({ status: 200, body: planView }),
      'GET /api/v1/projects/p1/execution': () => ({ status: 200, body: { state: { status: 'PAUSED', startedBy: 'u1',
        startedAt: '2026-11-06T10:00:00Z', pauseReason: 'The DEVELOPMENT stage is in the target scope but the requester lacks the DEVELOPER capability.',
        pendingApprovalId: null, pendingCheckpoint: null, fixCycles: 1, updatedAt: '2026-11-06T10:00:00Z' },
        stages: stages({ ARCHITECTURE: 'COMPLETE', DEVELOPMENT: 'BLOCKED', TESTING: 'NOT_PERFORMED' }) } }),
      'GET /api/v1/projects/p1/implementation-plan': () => ({ status: 200, body: { version: 2, summary: 'Two steps', inputs: {},
        agentSessionId: 's2', createdAt: '2026-11-06T10:00:00Z', items: [{ key: 'I1', title: 'Registration form', requirementKeys: ['FR-001'] }] } }),
      'POST /api/v1/projects/p1/execution/resume': () => ({ status: 200, body: { state: null, stages: [] } }),
    });
    renderAt('/projects/p1');
    expect(await screen.findByText(/lacks the DEVELOPER capability/)).toBeInTheDocument();
    expect(screen.getByText('Fix cycles: 1 of 3')).toBeInTheDocument();
    const stageList = screen.getByRole('list', { name: 'Stages' });
    expect(stageList).toHaveTextContent('Development: Blocked');
    expect(stageList).toHaveTextContent('Testing: Not performed');
    expect(await screen.findByText('Implementation plan v2')).toBeInTheDocument();
    expect(screen.getByRole('list', { name: 'Implementation plan items' })).toHaveTextContent('I1 Registration form');
    await userEvent.click(screen.getByRole('button', { name: 'Resume' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/execution/resume'))).toBe(true));
  });

  it('shows the delivery summary of a limited-scope delivery without control buttons for viewers', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': baselined([...ownerOps, 'PLAN_READ']),
      'GET /api/v1/projects/p1/plan': () => ({ status: 200, body: planView }),
      'GET /api/v1/projects/p1/execution': () => ({ status: 200, body: { state: { status: 'COMPLETED', startedBy: 'u1',
        startedAt: '2026-11-06T10:00:00Z', pauseReason: null, pendingApprovalId: null, pendingCheckpoint: null, fixCycles: 0,
        updatedAt: '2026-11-06T10:00:00Z' }, stages: stages({ ARCHITECTURE: 'COMPLETE', DEVELOPMENT: 'COMPLETE' }) } }),
      'GET /api/v1/projects/p1/implementation-plan': () => ({ status: 204 }),
      'GET /api/v1/projects/p1/delivery-summary': () => ({ status: 200, body: { project: 'SHOP — Web shop', generatedAt: 'x', plan: 'Plan v1',
        stages: [], performed: ['ARCHITECTURE', 'DEVELOPMENT'], notPerformed: ['TESTING: Outside the target scope.'], tasks: [],
        openDefects: [], openFindings: [],
        evidence: { architecturePackageHash: 'a'.repeat(64), implementationPlanHash: null, repositoryHead: 'b'.repeat(40), pullRequests: 1 },
        releaseNote: 'Limited scope: stages were not performed, so the project cannot be marked ready for release (BR-42).' } }),
    });
    renderAt('/projects/p1');
    expect(await screen.findByText('Delivery summary')).toBeInTheDocument();
    expect(screen.getByText('Performed: Architecture, Development')).toBeInTheDocument();
    expect(screen.getByText('Not performed: TESTING: Outside the target scope.')).toBeInTheDocument();
    expect(screen.getByText(/cannot be marked ready for release/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Pause' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Ask the Orchestrator for a plan' })).not.toBeInTheDocument();
  });

  it('shows architecture artifacts with what they rest on, ADRs and open change requests', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': baselined(),
      'GET /api/v1/projects/p1/architecture': () => ({ status: 200, body: {
        artifactTypes: ['SYSTEM_CONTEXT', 'DATA_MODEL'], packageHash: 'c'.repeat(64),
        artifacts: [{ artifactType: 'SYSTEM_CONTEXT', version: 2, title: 'Context', content: 'Customers use the shop.',
          basis: [{ statement: 'Customers register', classification: 'CONFIRMED_REQUIREMENT', requirementKeys: ['FR-001'] },
            { statement: 'Mail is available', classification: 'ASSUMPTION' }],
          inputs: {}, changeNote: 'Added a mail queue', createdBy: 'u1', agentSessionId: 's1', createdAt: '2026-11-06T10:00:00Z' }],
        diagrams: [{ id: 'd1', diagramKey: 'ctx', versionNo: 1, artifactType: null, title: 'Context diagram', format: 'PLANTUML',
          source: '@startuml\nactor Customer\n@enduml', createdAt: '2026-11-06T10:00:00Z' }],
        adrs: [{ key: 'ADR-001', version: 1, title: 'Modular monolith', status: 'ACCEPTED', context: 'Small team', decision: 'One deployable',
          alternatives: 'Microservices', consequences: 'Simple operations', supersedes: null, requirementKeys: [], createdAt: 'x' }],
        changeRequests: [{ key: 'ACR-001', title: 'Mail queue', description: 'Sync mail blocks', affected: [], status: 'OPEN',
          resolution: null, createdAt: 'x', resolvedAt: null }],
      } }),
    });
    renderAt('/projects/p1/architecture');
    expect(await screen.findByText('System context: Context')).toBeInTheDocument();
    expect(screen.getByText('Confirmed requirement')).toBeInTheDocument();
    expect(screen.getByText('Assumption')).toBeInTheDocument();
    expect(screen.getByText(/Customers register \(FR-001\)/)).toBeInTheDocument();
    expect(screen.getByText(/Open change requests: ACR-001/)).toBeInTheDocument();
    expect(screen.getByText(/ADR-001 Modular monolith/)).toBeInTheDocument();
    expect(screen.getByText(/actor Customer/)).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Architecture change requests' })).toHaveTextContent('open');
  });
});
