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


const testerOps = [...ownerOps, 'TEST_READ', 'TEST_DESIGN', 'TEST_EXECUTE', 'TEST_MANUAL_RECORD'];
const proj = (ops = testerOps) => () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: ops }),
  headers: { ETag: '"4"' } });
const tc = (key: string, extra: Record<string, unknown> = {}) => ({
  id: key.toLowerCase(), key, planId: 'p', status: 'ACTIVE', version: 1, title: `Case ${key}`, requirementKeys: ['FR-001'],
  category: 'POSITIVE', objective: 'Check it', preconditions: '', environment: '', testData: '', steps: ['Open', 'Check'],
  expected: 'Works', executionMode: 'AUTOMATED', automationRef: null, tags: ['smoke'], nfrTarget: null, changeNote: '',
  agentSessionId: null, updatedAt: '2026-11-10T10:00:00Z', latest: null, ...extra,
});
const common = {
  'GET /api/v1/auth/me': me,
  'GET /api/v1/projects/p1/test-runs': () => ({ status: 200, body: [] }),
  'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [] }),
};

describe('testing section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists cases with labelled results and records a manual result', async () => {
    const calls = stubApi({
      ...common,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/test-cases': () => ({ status: 200, body: [
        tc('TC-0001', { latest: { status: 'PASS', label: 'AUTOMATED', environment: 'chromium', executedAt: '2026-11-10T10:00:00Z' } }),
        tc('TC-0002', { executionMode: 'MANUAL' }),
      ] }),
      'GET /api/v1/test-cases/tc-0002': () => ({ status: 200, body: { case: tc('TC-0002', { executionMode: 'MANUAL' }), versions: [],
        executions: [{ id: 'e1', caseVersionId: 'v', status: 'NOT_RUN', label: 'AI-HEURISTIC', environment: 'AI heuristic review',
          executorType: 'AGENT_JOB', executedBy: 'u1', actual: 'No visible label', evidence: [], measurements: { heuristicVerdict: 'CONCERNS' },
          nfrResult: null, commitSha: null, purpose: 'TEST_STAGE', sandboxRunId: null, testRunId: null, executedAt: '2026-11-10T10:00:00Z' }] } }),
      'POST /api/v1/test-cases/tc-0002/executions': () => ({ status: 201, body: {} }),
    });
    renderAt('/projects/p1/testing');
    const table = await screen.findByRole('table', { name: 'Test cases' });
    expect(table).toHaveTextContent('pass · Automated');
    await userEvent.click(screen.getByText('Case TC-0002'));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(/AI heuristic · concerns/)).toBeInTheDocument();
    expect(within(dialog).getByRole('table', { name: 'Executions' })).not.toHaveTextContent('pass');
    await userEvent.type(within(dialog).getByLabelText('Actual result'), 'Works as described');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Record result' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/executions'))).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ status: 'PASS', actual: 'Works as described', environment: '',
      corrects: null });
  });

  it('corrects a person\'s result with a new record that names it (DATA-10)', async () => {
    const human = { id: 'e2', caseVersionId: 'v', status: 'FAIL', label: 'HUMAN-EXECUTED', environment: 'Firefox 140',
      executorType: 'HUMAN', executedBy: 'u1', actual: 'Signed in anyway', evidence: [], measurements: null, nfrResult: null,
      commitSha: null, purpose: 'MANUAL', sandboxRunId: null, testRunId: null, executedAt: '2026-11-10T10:00:00Z', corrects: null };
    const calls = stubApi({
      ...common,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/test-cases': () => ({ status: 200, body: [tc('TC-0002', { executionMode: 'MANUAL' })] }),
      'GET /api/v1/test-cases/tc-0002': () => ({ status: 200, body: { case: tc('TC-0002', { executionMode: 'MANUAL' }), versions: [],
        executions: [human] } }),
      'POST /api/v1/test-cases/tc-0002/executions': () => ({ status: 201, body: {} }),
    });
    renderAt('/projects/p1/testing');
    await userEvent.click(await screen.findByText('Case TC-0002'));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(await within(dialog).findByRole('button', { name: 'Correct' }));
    expect(within(dialog).getByRole('heading', { name: 'Correct a result' })).toBeInTheDocument();
    const env = within(dialog).getByLabelText('Environment');
    await userEvent.clear(env);
    await userEvent.type(env, 'Firefox 141');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Record correction' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ status: 'FAIL', actual: 'Signed in anyway',
      environment: 'Firefox 141', corrects: 'e2' });
  });

  it('hides result recording without the manual-record right', async () => {
    stubApi({
      ...common,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'TEST_READ']),
      'GET /api/v1/projects/p1/test-cases': () => ({ status: 200, body: [tc('TC-0001')] }),
      'GET /api/v1/test-cases/tc-0001': () => ({ status: 200, body: { case: tc('TC-0001'), versions: [], executions: [] } }),
    });
    renderAt('/projects/p1/testing');
    await userEvent.click(await screen.findByText('Case TC-0001'));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('Not executed yet.')).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Record result' })).not.toBeInTheDocument();
  });

  it('runs a suite and shows results, coverage and the report', async () => {
    const calls = stubApi({
      ...common,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/test-cases': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/test-suites': () => ({ status: 200, body: [{ id: 's', key: 'TS-01', name: 'Regression', tags: ['regression'],
        runner: 'PYTEST', environmentAsset: null }] }),
      'GET /api/v1/projects/p1/test-suite-runs': () => ({ status: 200, body: [{ id: 'r', runner: 'PYTEST', status: 'INGESTED',
        purpose: 'MANUAL', selectedCases: [{ key: 'TC-0001' }, { key: 'TC-0002' }], sandboxRunId: 'x', createdAt: '2026-11-10T10:00:00Z',
        summary: { PASS: 1, FAIL: 1, BLOCKED: 0, NOT_RUN: 0, notes: [] } }] }),
      'POST /api/v1/projects/p1/test-suites/TS-01/runs': () => ({ status: 202, body: { testRunId: 'r2', cases: ['TC-0001'] } }),
      'GET /api/v1/projects/p1/coverage': () => ({ status: 200, body: { baselineNo: 1, requirements: 2, covered: 1, passing: 0, rows: [
        { key: 'FR-001', type: 'FUNCTIONAL', text: 'Search', status: 'FAIL', cases: [{ key: 'TC-0001', title: 't', latestStatus: 'FAIL', latestLabel: 'AUTOMATED' }] },
        { key: 'FR-002', type: 'FUNCTIONAL', text: 'Sign in', status: 'NO_CASES', cases: [] }] } }),
      'GET /api/v1/projects/p1/test-report': () => ({ status: 200, body: { basis: 'Computed from 3 stored execution(s)',
        functional: { PASS: 1, FAIL: 1, BLOCKED: 0, NOT_RUN: 0 }, nonFunctional: { PASS: 1, FAIL: 0, BLOCKED: 0, NOT_RUN: 0 },
        byLabel: { AUTOMATED: 3, 'HUMAN-EXECUTED': 0, 'AI-HEURISTIC': 1 }, casesNotExecuted: 0,
        failingOrBlocked: [{ case: 'TC-0002', title: 'Totals', status: 'FAIL', environment: '', label: 'AUTOMATED', actual: 'expected 10' }],
        performance: [{ case: 'TC-0005', title: 'Load', result: 'TARGET_MET', target: null, measurements: { 'http_req_duration.p(95)': 42.25 } }],
        aiHeuristic: [{ case: 'TC-0003', verdict: 'CONCERNS', observations: 'No label' }] } }),
    });
    renderAt('/projects/p1/testing');
    await userEvent.click(await screen.findByRole('tab', { name: 'Suites and runs' }));
    expect(await screen.findByRole('table', { name: 'Suite runs' })).toHaveTextContent('1 pass · 1 fail · 0 blocked · 0 not run');
    await userEvent.click(screen.getByRole('button', { name: 'Run TS-01' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/TS-01/runs'))).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.headers.get('Idempotency-Key')).toBeTruthy();
    await userEvent.click(screen.getByRole('tab', { name: 'Coverage' }));
    expect(await screen.findByText(/1 of 2 requirements have test cases; 0 pass/)).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Requirement coverage' })).toHaveTextContent('no cases');
    await userEvent.click(screen.getByRole('tab', { name: 'Report' }));
    expect(await screen.findByText(/Computed from 3 stored/)).toBeInTheDocument();
    expect(screen.getByText(/TC-0005 Load: target met · p95 42.3 ms/)).toBeInTheDocument();
    expect(screen.getByText('AI heuristic reviews (not pass or fail)')).toBeInTheDocument();
  });
});
