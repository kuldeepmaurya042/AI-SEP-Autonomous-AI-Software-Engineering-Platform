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


const approvalRow = {
  id: 'a1', projectId: 'p1', checkpoint: 'REQUIREMENT_BASELINE', artifactType: 'baseline', artifactId: 'b1',
  artifactHash: 'ab'.repeat(32), summary: 'Baseline v1: 42 requirements', requestedBy: null, requestedAt: '2026-10-31T10:00:00Z',
  decision: 'PENDING', decidedBy: null, deciderRole: null, decisionType: null, comment: null, decidedAt: null,
};
const checkpoints = ['REQUIREMENT_BASELINE', 'ARCHITECTURE', 'DEVELOPMENT_PLAN', 'DEVELOPMENT_COMPLETION', 'TESTING_COMPLETION', 'FINAL_RELEASE']
  .map((c) => ({ checkpoint: c, required: true, mandatoryAllModes: c === 'REQUIREMENT_BASELINE', latest: c === 'REQUIREMENT_BASELINE' ? approvalRow : null }));

function approvalRoutes(projectOverrides: Record<string, unknown>, sessionBody = session) {
  return {
    'GET /api/v1/auth/me': () => ({ status: 200, body: sessionBody }),
    'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'BASELINE_PENDING', allowedOperations: [...ownerOps, 'CHECKPOINT_DECIDE', 'OPTIN_READ', 'OPTIN_REQUEST'], ...projectOverrides }), headers: { ETag: '"4"' } }),
    'GET /api/v1/projects/p1/approvals': () => ({ status: 200, body: { checkpoints, history: [approvalRow] } }),
    'GET /api/v1/projects/p1/destructive-authorizations': () => ({ status: 200, body: [] }),
  };
}

describe('approvals and governance', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lets the Owner approve a checkpoint without a comment but requires one to reject', async () => {
    const calls = stubApi({ ...approvalRoutes({}), 'POST /api/v1/approvals/a1/decision': () => ({ status: 200, body: approvalRow }) });
    renderAt('/projects/p1/approvals');
    await userEvent.click(await screen.findByRole('button', { name: 'Decide' }));
    expect(screen.getByRole('button', { name: 'Reject' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ decision: 'APPROVED', comment: null }));
    // The decision can change the project state, so the project (and its allowed operations) is fetched again.
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET' && c.url === '/api/v1/projects/p1').length).toBeGreaterThan(1));
  });

  it('lists document deliverables for the Owner to decide, apart from the checkpoints', async () => {
    const deliverable = { ...approvalRow, id: 'a7', checkpoint: 'DOCUMENT_DELIVERABLE', artifactType: 'generated-document',
      artifactId: 'd1', summary: 'SHOP-ADR-001 v1 — Architecture Decision Records' };
    const calls = stubApi({ ...approvalRoutes({}), 'GET /api/v1/projects/p1/approvals': () => ({ status: 200, body: {
      checkpoints: checkpoints.map((c) => ({ ...c, latest: null })), history: [deliverable] } }),
      'POST /api/v1/approvals/a7/decision': () => ({ status: 200, body: deliverable }) });
    renderAt('/projects/p1/approvals');
    const table = await screen.findByRole('table', { name: 'Document deliverables' });
    expect(within(table).getByText(/SHOP-ADR-001 v1/)).toBeInTheDocument();
    await userEvent.click(within(table).getByRole('button', { name: 'Decide' }));
    expect(screen.getByRole('dialog')).toHaveTextContent('Document deliverable');
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.url).toBe('/api/v1/approvals/a7/decision'));
  });

  it('marks an administrator decision as an override that needs a justification', async () => {
    const admin = { state: 'FULL', user: { id: 'a9', username: 'root', displayName: 'Root', role: 'ADMIN', mfaEnabled: true } };
    const calls = stubApi({ ...approvalRoutes({ myRole: null }, admin), 'POST /api/v1/approvals/a1/decision': () => ({ status: 200, body: approvalRow }) });
    renderAt('/projects/p1/approvals');
    await userEvent.click(await screen.findByRole('button', { name: 'Override' }));
    expect(screen.getByText(/recorded as an administrator override/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeDisabled();
    await userEvent.type(screen.getByLabelText('Justification (required)'), 'Owner on leave');
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ decision: 'APPROVED', comment: 'Owner on leave' }));
  });

  it('requires reading the disclosure before requesting a cloud AI scope', async () => {
    const calls = stubApi({
      ...approvalRoutes({}),
      'GET /api/v1/projects/p1/optins': () => ({ status: 200, body: {
        scopes: [{ scope: 'REQ_DOCS', status: 'NONE', optInId: null, disclosureVersion: null, requestedAt: null, decidedAt: null, comment: null },
          { scope: 'SOURCE_CODE', status: 'APPROVED', optInId: 'o2', disclosureVersion: 1, requestedAt: null, decidedAt: null, comment: null }],
        currentDisclosure: { version: 3, text: 'What is sent: requirements. To whom: Anthropic.', providerMode: 'Anthropic API', publishedAt: '2026-10-31T10:00:00Z' } } }),
      'POST /api/v1/projects/p1/optins/REQ_DOCS/request': () => ({ status: 201, body: {} }),
    });
    renderAt('/projects/p1/cloud-ai');
    expect(await screen.findByText('Approved')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Request' }));
    expect(screen.getByLabelText('Disclosure')).toHaveTextContent('To whom: Anthropic.');
    expect(screen.getByRole('button', { name: 'Send request' })).toBeDisabled();
    await userEvent.click(screen.getByLabelText('I have read this disclosure'));
    await userEvent.click(screen.getByRole('button', { name: 'Send request' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ disclosureVersion: 3 }));
  });

  it('shows the administrator the disclosure version the Owner accepted when approving', async () => {
    const admin = { state: 'FULL', user: { id: 'a9', username: 'root', displayName: 'Root', role: 'ADMIN', mfaEnabled: true } };
    const calls = stubApi({
      'GET /api/v1/auth/me': () => ({ status: 200, body: admin }),
      'GET /api/v1/admin/optin-requests': () => ({ status: 200, body: [{ id: 'o1', projectId: 'p1', projectKey: 'SHOP', projectName: 'Web shop',
        scope: 'REQ_DOCS', status: 'REQUESTED', disclosureVersion: 2, requestedAt: '2026-10-31T10:00:00Z', decidedAt: null, comment: null }] }),
      'GET /api/v1/admin/disclosures': () => ({ status: 200, body: [
        { version: 3, text: 'Newer text', providerMode: 'm', publishedAt: '2026-10-31T11:00:00Z' },
        { version: 2, text: 'Accepted text v2', providerMode: 'm', publishedAt: '2026-10-31T09:00:00Z' }] }),
      'POST /api/v1/admin/optin-requests/o1/approve': () => ({ status: 200, body: {} }),
    });
    renderAt('/admin/governance');
    await userEvent.click(await screen.findByRole('button', { name: 'Review' }));
    expect(await screen.findByLabelText('Disclosure')).toHaveTextContent('Accepted text v2');
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ disclosureVersion: 2, comment: null }));
  });
});
