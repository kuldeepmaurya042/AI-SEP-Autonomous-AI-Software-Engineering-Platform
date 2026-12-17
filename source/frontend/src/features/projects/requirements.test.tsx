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



const requirement = {
  id: 'r1', key: 'FR-001', type: 'FUNCTIONAL', status: 'PROPOSED', version: 2, text: 'Customers can pay by card.', priority: 'MUST',
  acceptanceCriteria: 'A card payment completes an order', sourceRefs: [{ documentId: 'd1', version: 1, location: 'section Shop' }],
  rationale: '', changeNote: '', createdBy: 'u1', agentSessionId: 's1', createdAt: '2026-11-05T10:00:00Z', updatedAt: '2026-11-05T10:00:00Z',
};

const question = (overrides: Record<string, unknown> = {}) => ({
  id: 'q1', key: 'Q-001', round: 'Round 1', category: 'INTEGRATION', lens: null, text: 'Which payment provider?',
  reason: 'The integration depends on it', impact: 'Payments cannot be designed', priority: 'MANDATORY',
  suggestedAnswers: ['Stripe', 'Adyen'], relatedRequirementKeys: ['FR-001'], status: 'OPEN', parentKey: null, duplicateOfKey: null,
  answer: null, ...overrides,
});

const reqOps = [...ownerOps, 'REQUIREMENT_EDIT', 'ANALYST_RUN', 'CLARIFICATION_ANSWER', 'BASELINE_EXPORT', 'CHANGE_REQUEST_CREATE'];

describe('requirements and clarifications', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists requirements with sources, edits with the expected version and starts the analysis', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'ANALYSIS', allowedOperations: reqOps,
        ai: { available: true, reason: null } }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/requirements': () => ({ status: 200, body: [requirement] }),
      'PATCH /api/v1/requirements/r1': () => ({ status: 200, body: { ...requirement, version: 3 } }),
      'POST /api/v1/projects/p1/analysis': () => ({ status: 202, body: { sessionId: 's2', jobId: 'j2' } }),
      'GET /api/v1/requirements/r1/versions': () => ({ status: 200, body: [{ version: 1, type: 'FUNCTIONAL', status: 'PROPOSED',
        text: 'Pay by card', priority: 'MUST', acceptanceCriteria: '', sourceRefs: [], changeNote: '', createdBy: 'u1',
        agentSessionId: 's1', createdAt: '2026-11-05T10:00:00Z' }, { version: 2, type: 'FUNCTIONAL', status: 'PROPOSED',
        text: 'Pay by gift card', priority: 'MUST', acceptanceCriteria: '', sourceRefs: [], changeNote: 'gift cards', createdBy: 'u1',
        agentSessionId: null, createdAt: '2026-11-05T11:00:00Z' }] }),
    });
    renderAt('/projects/p1/requirements');
    expect(await screen.findByText('Customers can pay by card.')).toBeInTheDocument();
    expect(screen.getByText('Document v1, section Shop')).toBeInTheDocument();
    expect(screen.getByText('Proposed by the Analyst')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'History' }));
    expect(await screen.findByText('Pay by card')).toBeInTheDocument();
    expect(screen.getByText('gift', { exact: false, selector: 'ins' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Close' }));

    await userEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await userEvent.type(screen.getByLabelText('Reason for the change'), 'clarified');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
    expect(calls.find((c) => c.method === 'PATCH')!.body).toMatchObject({ expectedVersion: 2, changeNote: 'clarified' });

    await userEvent.click(screen.getByRole('button', { name: 'Run requirements analysis' }));
    await userEvent.click(screen.getByRole('button', { name: 'Start' }));
    expect(await screen.findByText(/The Requirements Analyst started/)).toBeInTheDocument();
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toMatchObject({ mode: 'EXTRACT' });
    expect(post.headers.get('Idempotency-Key')).toBeTruthy();
  });

  it('answers questions, marks duplicates and counts open mandatory questions', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'CLARIFICATION', allowedOperations: reqOps,
        ai: { available: true, reason: null } }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/questionnaire': () => ({ status: 200, body: [question(),
        question({ id: 'q2', key: 'Q-002', priority: 'OPTIONAL', text: 'Retention?', suggestedAnswers: [], duplicateOfKey: null }),
        question({ id: 'q3', key: 'Q-003', text: 'Which provider again?', duplicateOfKey: 'Q-001' })] }),
      'PUT /api/v1/questions/q1/answer': () => ({ status: 200, body: question() }),
    });
    renderAt('/projects/p1/clarifications');
    expect(await screen.findByText('Which payment provider?')).toBeInTheDocument();
    expect(screen.getByText('1 mandatory question(s) open')).toBeInTheDocument();
    expect(screen.queryByText('Which provider again?')).not.toBeInTheDocument();
    expect(screen.getByLabelText("I don't know yet; record this as an assumption")).toBeInTheDocument();

    const q1 = screen.getByRole('region', { name: 'Q-001' });
    await userEvent.click(within(q1).getByLabelText('Stripe'));
    await userEvent.type(within(q1).getByLabelText('Your answer'), 'Stripe for now');
    await userEvent.click(within(q1).getByRole('button', { name: 'Submit answer' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
    expect(calls.find((c) => c.method === 'PUT')!.body).toEqual({ answerText: 'Stripe for now', selectedOptions: ['Stripe'],
      asAssumption: false, finalAnswer: true });

    await userEvent.click(screen.getByLabelText('Show'));
    await userEvent.click(screen.getByRole('option', { name: 'All questions' }));
    expect(await screen.findByText('This repeats Q-001; answer that question instead.')).toBeInTheDocument();
  });

  it('drafts a baseline and links the approved one to its exports', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'CLARIFICATION', allowedOperations: reqOps }),
        headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/requirements': () => ({ status: 200, body: [requirement] }),
      'GET /api/v1/projects/p1/baselines': () => ({ status: 200, body: [{ id: 'b1', baselineNo: 1, status: 'APPROVED', contentHash: 'abc',
        summary: 'First', approvalId: 'a1', changeRequestId: null, createdAt: '2026-11-05T10:00:00Z', decidedAt: null, items: 1 }] }),
      'GET /api/v1/projects/p1/change-requests': () => ({ status: 200, body: [] }),
      'GET /api/v1/baselines/b1': () => ({ status: 200, body: { baseline: {}, requirements: [{ key: 'FR-001', type: 'FUNCTIONAL',
        priority: 'MUST', status: 'CONFIRMED', text: 'Customers can pay by card.', acceptanceCriteria: '', version: 2 }], registers: {} } }),
      'POST /api/v1/projects/p1/baseline-draft': () => ({ status: 422, body: { status: 422, code: 'MANDATORY_QUESTIONS_OPEN',
        detail: '1 mandatory question(s) are still open.' } }),
    });
    renderAt('/projects/p1/requirements');
    await userEvent.click(await screen.findByRole('tab', { name: 'Baselines and changes' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Create draft' }));
    expect(await screen.findByText('1 mandatory question(s) are still open.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(true);
    expect(screen.getByRole('button', { name: 'New change request' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Open' }));
    expect(await screen.findByRole('link', { name: 'Excel' })).toHaveAttribute('href', '/api/v1/baselines/b1/export?format=xlsx');
  });

  it('submits a change request that adds a requirement with its type and priority', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINED', allowedOperations: reqOps }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/requirements': () => ({ status: 200, body: [requirement] }),
      'GET /api/v1/projects/p1/baselines': () => ({ status: 200, body: [{ id: 'b1', baselineNo: 1, status: 'APPROVED', contentHash: 'abc',
        summary: 'First', approvalId: 'a1', changeRequestId: null, createdAt: '2026-11-05T10:00:00Z', decidedAt: null, items: 1 }] }),
      'GET /api/v1/projects/p1/change-requests': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects/p1/change-requests': () => ({ status: 201, body: {} }),
    });
    renderAt('/projects/p1/requirements');
    await userEvent.click(await screen.findByRole('tab', { name: 'Baselines and changes' }));
    expect(screen.queryByRole('button', { name: 'Create draft' })).not.toBeInTheDocument();
    await userEvent.click(await screen.findByRole('button', { name: 'New change request' }));
    await userEvent.type(screen.getByLabelText(/^Title/), 'Gift cards');
    await userEvent.click(screen.getByLabelText('Change'));
    await userEvent.click(screen.getByRole('option', { name: 'Add' }));
    await userEvent.type(screen.getByLabelText('Requirement'), 'Pay with a gift card.');
    await userEvent.click(screen.getByRole('button', { name: 'Submit for approval' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toMatchObject({ title: 'Gift cards',
      changes: [{ action: 'ADD', type: 'FUNCTIONAL', priority: 'MUST', text: 'Pay with a gift card.' }] });
  });
});
