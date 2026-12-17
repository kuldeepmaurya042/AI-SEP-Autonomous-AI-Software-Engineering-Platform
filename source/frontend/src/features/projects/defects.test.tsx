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

const defect = (key: string, extra: Record<string, unknown> = {}) => ({
  id: key.toLowerCase(), projectId: 'p1', defectKey: key, title: `Defect ${key}`, description: '', severity: 'HIGH', status: 'NEW',
  stepsToReproduce: '1. Open', expected: 'Refused', actual: 'Accepted', environment: 'Firefox', source: 'TEST_EXECUTION',
  assigneeId: null, fixCommit: null, fixedAt: null, createdBy: 'u1', agentSessionId: null, createdAt: '2026-11-10T10:00:00Z',
  updatedAt: '2026-11-10T10:00:00Z', version: 1, ...extra,
});
const detail = (d: ReturnType<typeof defect>, extra: Record<string, unknown> = {}) => ({
  defect: d, links: [{ id: 'l1', linkType: 'TEST_CASE', target: 'TC-0001', label: 'Sign in', createdAt: '2026-11-10T10:00:00Z' }],
  history: [{ id: 'h1', from: null, to: 'NEW', actorId: 'u1', actorKind: 'HUMAN', agentRole: null, comment: 'Raised', evidence: {},
    at: '2026-11-10T10:00:00Z' }],
  requests: [], available: [], retestCandidates: [], ...extra,
});
const members = () => ({ status: 200, body: [
  { userId: 'u1', username: 'alice', displayName: 'Alice', active: true, role: 'OWNER', addedAt: '2026-11-10T10:00:00Z' },
  { userId: 'u2', username: 'dave', displayName: 'Dave', active: true, role: 'CONTRIBUTOR', addedAt: '2026-11-10T10:00:00Z' }] });

describe('defects section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists, filters and exports defects', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'DEFECT_READ']),
      'GET /api/v1/projects/p1/defects\\?.*': () => ({ status: 200, body: [defect('DEF-0001'), defect('DEF-0002', { severity: 'LOW',
        status: 'RETEST', source: 'MANUAL' })] }),
    });
    renderAt('/projects/p1/defects');
    const table = await screen.findByRole('table', { name: 'Defects' });
    expect(table).toHaveTextContent('Defect DEF-0001');
    expect(table).toHaveTextContent('Ready for retest');
    expect(screen.queryByRole('button', { name: 'Raise a defect' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'CSV' })).toHaveAttribute('href', '/api/v1/projects/p1/defects/export?format=csv');
    await userEvent.type(screen.getByLabelText('Search'), 'sign');
    await waitFor(() => expect(calls.some((c) => c.url.includes('q=sign'))).toBe(true));
    expect(screen.getByRole('link', { name: 'Excel' })).toHaveAttribute('href', '/api/v1/projects/p1/defects/export?format=xlsx&q=sign');
  });

  it('assigns a defect through the transitions the server offers', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'DEFECT_READ', 'DEFECT_RAISE']),
      'GET /api/v1/projects/p1/members': members,
      'GET /api/v1/projects/p1/defects\\?.*': () => ({ status: 200, body: [defect('DEF-0001')] }),
      'GET /api/v1/defects/def-0001': () => ({ status: 200, body: detail(defect('DEF-0001'), { available: [
        { to: 'ASSIGNED', needs: 'ASSIGNEE', request: false }, { to: 'REJECTED', needs: 'COMMENT', request: false },
        { to: 'DEFERRED', needs: 'JUSTIFICATION', request: true }] }) }),
      'POST /api/v1/defects/def-0001/transitions': () => ({ status: 200, body: { status: 'ASSIGNED', pendingOwner: false } }),
    });
    renderAt('/projects/p1/defects');
    await userEvent.click(await screen.findByText('Defect DEF-0001'));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByRole('button', { name: 'Ask the Owner: Deferred' })).toBeInTheDocument();
    expect(within(dialog).getByRole('table', { name: 'Links' })).toHaveTextContent('TC-0001');
    expect(within(dialog).queryByRole('button', { name: 'Closed' })).not.toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Assigned' }));
    await userEvent.click(within(dialog).getByLabelText('Assignee'));
    await userEvent.click(await screen.findByRole('option', { name: 'Dave (dave)' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/transitions'))).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ to: 'ASSIGNED', assigneeId: 'u2' });
  });

  it('closes with a passing re-execution and lets the Owner decide a request', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'DEFECT_READ', 'DEFECT_RAISE', 'DEFECT_VERIFY', 'DEFECT_OWNER_DECIDE']),
      'GET /api/v1/projects/p1/members': members,
      'GET /api/v1/projects/p1/defects\\?.*': () => ({ status: 200, body: [defect('DEF-0001', { status: 'RETEST' })] }),
      'GET /api/v1/defects/def-0001': () => ({ status: 200, body: detail(defect('DEF-0001', { status: 'RETEST', fixCommit: 'abcdef1234567',
        assigneeId: 'u2' }), {
        available: [{ to: 'CLOSED', needs: 'PASSING_RETEST', request: false }, { to: 'REOPENED', needs: 'FAILING_RETEST', request: false }],
        retestCandidates: [{ id: 'e-pass', caseKey: 'TC-0001', status: 'PASS', label: 'HUMAN-EXECUTED', environment: 'Firefox',
          executedAt: '2026-11-10T11:00:00Z' }, { id: 'e-fail', caseKey: 'TC-0001', status: 'FAIL', label: 'AUTOMATED', environment: '',
          executedAt: '2026-11-10T11:30:00Z' }],
        requests: [{ id: 'r1', targetStatus: 'DEFERRED', justification: 'Cosmetic', requestedBy: 'u2', status: 'PENDING',
          decisionComment: null, createdAt: '2026-11-10T10:00:00Z' }],
        history: [{ id: 'h2', from: 'FIXED', to: 'RETEST', actorId: null, actorKind: 'SYSTEM', agentRole: null, comment: 'Build run x',
          evidence: {}, at: '2026-11-10T10:30:00Z' }, { id: 'h1', from: 'IN_PROGRESS', to: 'FIXED', actorId: 'u2', actorKind: 'AGENT',
          agentRole: 'DEVELOPER', comment: '', evidence: {}, at: '2026-11-10T10:20:00Z' }] }) }),
      'POST /api/v1/defects/def-0001/transitions': () => ({ status: 200, body: { status: 'CLOSED', pendingOwner: false } }),
      'POST /api/v1/defects/def-0001/owner-request/decision': () => ({ status: 200, body: { status: 'DEFERRED' } }),
    });
    renderAt('/projects/p1/defects');
    await userEvent.click(await screen.findByText('Defect DEF-0001'));
    const dialog = await screen.findByRole('dialog');
    const history = await within(dialog).findByRole('table', { name: 'History' });
    expect(history).toHaveTextContent('Platform');
    expect(history).toHaveTextContent('developer agent for Dave');
    expect(within(dialog).getByText(/asked the Owner to mark this defect deferred: Cosmetic/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Closed' }));
    await userEvent.click(within(dialog).getByLabelText('Re-execution'));
    expect(screen.queryByRole('option', { name: /fail/ })).not.toBeInTheDocument();
    await userEvent.click(await screen.findByRole('option', { name: /TC-0001 pass/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/transitions'))).toBe(true));
    expect(calls.find((c) => c.url.endsWith('/transitions'))!.body).toEqual({ to: 'CLOSED', executionId: 'e-pass' });
    await userEvent.type(within(dialog).getByLabelText('Decision comment'), 'Agreed');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/decision'))).toBe(true));
    expect(calls.find((c) => c.url.endsWith('/decision'))!.body).toEqual({ approve: true, comment: 'Agreed' });
  });

  it('raises a defect from a failed execution under Testing', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1/test-runs': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/runs': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1': proj([...ownerOps, 'TEST_READ', 'DEFECT_READ', 'DEFECT_RAISE']),
      'GET /api/v1/projects/p1/test-cases': () => ({ status: 200, body: [{ id: 'tc1', key: 'TC-0001', planId: 'p', status: 'ACTIVE',
        version: 1, title: 'Sign in', requirementKeys: ['FR-001'], category: 'NEGATIVE', objective: 'o', preconditions: '',
        environment: '', testData: '', steps: ['Open'], expected: 'Refused', executionMode: 'MANUAL', automationRef: null, tags: [],
        nfrTarget: null, changeNote: '', agentSessionId: null, updatedAt: '2026-11-10T10:00:00Z', latest: null }] }),
      'GET /api/v1/test-cases/tc1': () => ({ status: 200, body: { case: { id: 'tc1', key: 'TC-0001', planId: 'p', status: 'ACTIVE',
        version: 1, title: 'Sign in', requirementKeys: ['FR-001'], category: 'NEGATIVE', objective: 'o', preconditions: '',
        environment: '', testData: '', steps: ['Open'], expected: 'Refused', executionMode: 'MANUAL', automationRef: null, tags: [],
        nfrTarget: null, changeNote: '', agentSessionId: null, updatedAt: '2026-11-10T10:00:00Z', latest: null }, versions: [],
        executions: [
          { id: 'e-fail', caseVersionId: 'v', status: 'FAIL', label: 'HUMAN-EXECUTED', environment: 'Firefox', executorType: 'HUMAN',
            executedBy: 'u1', actual: 'Accepted', evidence: [], measurements: null, nfrResult: null, commitSha: null, purpose: 'MANUAL',
            sandboxRunId: null, testRunId: null, executedAt: '2026-11-10T10:00:00Z' },
          { id: 'e-pass', caseVersionId: 'v', status: 'PASS', label: 'HUMAN-EXECUTED', environment: 'Firefox', executorType: 'HUMAN',
            executedBy: 'u1', actual: 'Refused', evidence: [], measurements: null, nfrResult: null, commitSha: null, purpose: 'MANUAL',
            sandboxRunId: null, testRunId: null, executedAt: '2026-11-10T09:00:00Z' }] } }),
      'POST /api/v1/projects/p1/defects': () => ({ status: 201, body: defect('DEF-0007') }),
    });
    renderAt('/projects/p1/testing');
    await userEvent.click(await screen.findByText('Sign in'));
    const dialog = await screen.findByRole('dialog');
    const raise = await within(dialog).findAllByRole('button', { name: 'Raise defect' });
    expect(raise).toHaveLength(1);
    await userEvent.click(raise[0]!);
    const form = await screen.findByRole('dialog', { name: 'Raise a defect from this execution' });
    await userEvent.click(within(form).getByRole('button', { name: 'Raise' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ severity: 'MEDIUM', executionId: 'e-fail', requirementKeys: [] });
    expect(await screen.findByText(/Raised DEF-0007/)).toBeInTheDocument();
  });
});
