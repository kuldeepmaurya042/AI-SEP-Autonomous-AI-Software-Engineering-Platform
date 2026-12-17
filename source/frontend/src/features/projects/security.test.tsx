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


const scope = (status: string, extra: Record<string, unknown> = {}) => ({
  id: `s-${status}`, version: status === 'CONFIRMED' ? 1 : 2, status, targets: [
    { type: 'TEST_ENVIRONMENT', ref: 'env/web.yaml', label: 'test environment env/web.yaml (http://web:8080)', authenticated: true,
      authHeaderName: 'Authorization' },
    { type: 'SOURCE', ref: 'repository', label: 'source snapshot', authenticated: false }],
  tools: ['ZAP_BASELINE', 'TRIVY_SECRET'], windowStart: '2026-11-01T00:00:00Z', windowEnd: '2099-01-01T00:00:00Z',
  authorizationStatement: 'The Owner authorizes scans of the sandbox.', createdBy: 'u1', agentSessionId: null,
  confirmedBy: status === 'CONFIRMED' ? 'u1' : null, confirmedAt: null, createdAt: '2026-11-10T10:00:00Z',
  active: status === 'CONFIRMED', ...extra,
});
const finding = (key: string, extra: Record<string, unknown> = {}) => ({
  id: key.toLowerCase(), key, title: `Finding ${key}`, description: 'desc', cwe: 798, severity: 'CRITICAL', status: 'NEW',
  tool: 'TRIVY_SECRET', ruleId: 'github-pat', location: { target: 'config.ini' }, confirmation: 'TOOL', reviewCategory: null,
  evidence: [], assigneeId: null, fixCommit: null, fixedAt: null, createdAt: '2026-11-10T10:00:00Z',
  updatedAt: '2026-11-10T10:00:00Z', ...extra,
});
const report = () => ({ status: 200, body: { tools: [
  { tool: 'TRIVY_SECRET', inScope: true, status: 'RAN', findings: 1, target: 'source snapshot' },
  { tool: 'TRIVY_FS', inScope: false, status: 'NOT_RUN', reason: 'no Trivy vulnerability database in the scanner image' }],
  blockingRelease: ['SF-0001'], unconfirmedReviewFindings: [] } });

describe('security section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows that no scan runs without a confirmed scope and lets a Security Tester confirm a draft', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'SECURITY_READ', 'SCAN_SANDBOX_TARGET']),
      'GET /api/v1/projects/p1/security/scopes': () => ({ status: 200, body: [scope('DRAFT', { agentSessionId: 'sess' })] }),
      'GET /api/v1/projects/p1/security/findings': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/report': report,
      'POST /api/v1/security/scopes/s-DRAFT/confirm': () => ({ status: 200, body: scope('CONFIRMED') }),
    });
    renderAt('/projects/p1/security');
    expect(await screen.findByText(/No confirmed scope/)).toBeInTheDocument();
    const draft = screen.getByLabelText('Scope version 2');
    expect(draft).toHaveTextContent('proposed by an agent');
    expect(draft).toHaveTextContent('(authenticated)');
    await userEvent.click(within(draft).getByRole('button', { name: 'Confirm this scope' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/confirm'))).toBe(true));
    expect(screen.getByRole('table', { name: 'Tools' })).toHaveTextContent('no Trivy vulnerability database');
    expect(screen.getByText(/block the release: SF-0001/)).toBeInTheDocument();
  });

  it('runs a scan from the confirmed scope and shows results; viewers get no controls', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'SECURITY_READ', 'SCAN_SANDBOX_TARGET']),
      'GET /api/v1/projects/p1/security/scopes': () => ({ status: 200, body: [scope('CONFIRMED')] }),
      'GET /api/v1/projects/p1/security/scans': () => ({ status: 200, body: [{ id: 'sc1', tool: 'TRIVY_FS', targetLabel: 'source snapshot',
        sandboxRunId: 'r1', purpose: 'MANUAL', status: 'NOT_RUN', summary: { reason: 'no Trivy vulnerability database' },
        requestedBy: 'u1', agentSessionId: null, createdAt: '2026-11-10T10:00:00Z', ingestedAt: '2026-11-10T10:01:00Z' }] }),
      'GET /api/v1/projects/p1/security/findings': () => ({ status: 200, body: [finding('SF-0001'),
        finding('SF-0002', { confirmation: 'AI_REVIEW', tool: 'AI_REVIEW', severity: 'HIGH', title: 'IDOR on orders' })] }),
      'GET /api/v1/projects/p1/security/report': report,
      'POST /api/v1/projects/p1/security/scans': () => ({ status: 202, body: { scanId: 'sc2', status: 'RUNNING',
        message: 'TRIVY_SECRET started on source snapshot.' } }),
    });
    renderAt('/projects/p1/security');
    const scans = await screen.findByRole('table', { name: 'Scans' });
    expect(scans).toHaveTextContent('not run');
    expect(screen.getByRole('table', { name: 'Findings' })).toHaveTextContent('AI review · unconfirmed');
    await userEvent.click(screen.getByLabelText('Tool'));
    await userEvent.click(await screen.findByRole('option', { name: 'trivy secret' }));
    await userEvent.click(screen.getByRole('button', { name: 'Run scan' }));
    expect(await screen.findByText(/TRIVY_SECRET started/)).toBeInTheDocument();
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toEqual({ tool: 'TRIVY_SECRET' });
  });

  it('shows only reading for a viewer', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(['SECURITY_READ']),
      'GET /api/v1/projects/p1/security/scopes': () => ({ status: 200, body: [scope('CONFIRMED')] }),
      'GET /api/v1/projects/p1/security/scans': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/findings': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/report': report,
    });
    renderAt('/projects/p1/security');
    expect(await screen.findByLabelText('Scope version 1')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Run scan' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Propose a scope' })).not.toBeInTheDocument();
  });

  it('confirms an AI review finding with evidence and moves a tool finding', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'SECURITY_READ', 'SECURITY_REVIEW', 'FINDING_TRIAGE']),
      'GET /api/v1/projects/p1/members': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/scopes': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/scans': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/security/findings': () => ({ status: 200, body: [finding('SF-0002', { confirmation: 'AI_REVIEW' })] }),
      'GET /api/v1/projects/p1/security/report': report,
      'GET /api/v1/security/findings/sf-0002': () => ({ status: 200, body: { finding: finding('SF-0002', { confirmation: 'AI_REVIEW' }),
        history: [], requests: [], available: [{ to: 'REJECTED', needs: 'COMMENT', request: false }] } }),
      'POST /api/v1/security/findings/sf-0002/confirm': () => ({ status: 200, body: finding('SF-0002', { confirmation: 'CONFIRMED' }) }),
    });
    renderAt('/projects/p1/security');
    await userEvent.click(await screen.findByText('Finding SF-0002'));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/needs confirmation evidence/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Assigned' })).not.toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText(/Evidence/), 'SF-0001');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/confirm'))).toBe(true));
    expect(calls.find((c) => c.url.endsWith('/confirm'))!.body).toEqual({ toolFinding: 'SF-0001' });
  });
});
