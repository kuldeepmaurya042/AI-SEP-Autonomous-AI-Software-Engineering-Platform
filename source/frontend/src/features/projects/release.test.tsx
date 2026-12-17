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



const relOps = [...ownerOps, 'RELEASE_READ', 'RELEASE_PREPARE', 'RELEASE_DEVIATION_RECORD', 'TRACEABILITY_READ'];
const proj = (ops = relOps) => () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: ops }),
  headers: { ETag: '"4"' } });

const HEAD = '0123456789abcdef0123456789abcdef01234567';
const criterion = (id: string, met: boolean, detail: string, evidence: { type: string; id: string; label: string }[] = []) =>
  ({ id, title: `Title ${id}`, met, detail, evidence });
const readiness = (preparable: boolean, openRelease: unknown = null) => ({
  projectState: 'IN_PROGRESS', commitSha: HEAD, ready: false, preparable, requiredDocuments: ['SRS', 'RTM'], openRelease,
  criteria: [
    criterion('REL-04', true, 'Build exited 0 at the release commit.', [{ type: 'RUN', id: 'r1', label: 'Build run r1' }]),
    criterion('REL-11', true, 'All 2 required documents are current.', [{ type: 'DOCUMENT_VERSION', id: 'v1', label: 'SHOP-SRS-001 v1' }]),
    criterion('REL-12', false, 'Without a test case or deviation: FR-002.'),
    criterion('REL-14', false, 'No release record at the release commit yet.'),
  ] });
const release = (status: string, extra: Record<string, unknown> = {}) => ({ id: 'r1', key: 'SHOP-R1', label: 'Release 1',
  commitSha: HEAD, status, manifestSha256: 'm', packageSha256: 'abc123', packageSize: 10, detail: '', approvalId: null, jobId: 'j1',
  createdAt: '2026-11-12T10:00:00Z', releasedAt: null, supersededAt: null, ...extra });
const stages = () => ({ status: 200, body: { projectState: 'IN_PROGRESS', stages: [
  { status: 'DEVELOPMENT_COMPLETE', met: true, reasons: [], metSince: '2026-11-12T10:00:00Z', evaluatedAt: '2026-11-12T10:00:00Z' },
  { status: 'TESTING_COMPLETE', met: false, reasons: ['TC-0001 has no automated result at the release commit.'], metSince: null,
    evaluatedAt: '2026-11-12T10:00:00Z' }] } });

describe('release section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows each criterion with evidence and the stage statuses, records a deviation and verifies the deployment', async () => {
    let deviations: unknown[] = [];
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/release-readiness': () => ({ status: 200, body: readiness(false) }),
      'GET /api/v1/projects/p1/stage-status': stages,
      'GET /api/v1/projects/p1/releases': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/deployment-verifications': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/release-deviations': () => ({ status: 200, body: deviations }),
      'POST /api/v1/projects/p1/release-deviations': (c) => {
        deviations = [{ id: 'dv1', ...(c.body as object), recordedBy: 'u1', createdAt: '2026-11-12T10:00:00Z', withdrawnBy: null,
          withdrawnAt: null }];
        return { status: 201, body: deviations[0] };
      },
      'POST /api/v1/release-deviations/dv1/withdraw': () => ({ status: 200, body: { status: 'WITHDRAWN' } }),
      'POST /api/v1/projects/p1/deployment-verifications': () => ({ status: 202, body: { id: 'x', runId: 'run9', commitSha: HEAD,
        guideVersionId: 'g', environment: null, commands: ['bash build.sh'], createdAt: '2026-11-12T10:00:00Z' } }),
    });
    renderAt('/projects/p1/release');
    const table = await screen.findByRole('table', { name: 'Release criteria' });
    expect(await within(table).findByText(/FR-002/)).toBeInTheDocument();
    expect(screen.getByText('2 of 4 criteria met')).toBeInTheDocument();
    expect(within(table).getByRole('link', { name: 'Build run r1' })).toHaveAttribute('href', '/api/v1/runs/r1/log');
    expect(within(table).getByRole('link', { name: 'SHOP-SRS-001 v1' })).toHaveAttribute('href', '/projects/p1/generated');
    const stageChips = await screen.findByLabelText('Stage status');
    expect(within(stageChips).getByText('Development complete: yes')).toBeInTheDocument();
    expect(screen.getByText(/TC-0001 has no automated result/)).toBeInTheDocument();
    // Not preparable: no prepare button.
    expect(screen.queryByRole('button', { name: 'Prepare release' })).toBeNull();

    const record = screen.getByRole('button', { name: 'Record deviation' });
    await userEvent.type(screen.getByLabelText('Requirement'), 'FR-002');
    await userEvent.type(screen.getByLabelText('Reason'), 'short');
    expect(record).toBeDisabled();
    await userEvent.type(screen.getByLabelText('Reason'), ' but verified by hand');
    await userEvent.click(record);
    await waitFor(() => expect(calls.find((c) => c.method === 'POST' && c.url.endsWith('release-deviations'))?.body)
      .toEqual({ requirementKey: 'FR-002', reason: 'short but verified by hand' }));
    const devTable = await screen.findByRole('table', { name: 'Deviations' });
    await userEvent.click(within(devTable).getByRole('button', { name: 'Withdraw' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/dv1/withdraw'))).toBe(true));

    await userEvent.click(screen.getByRole('button', { name: 'Verify deployment' }));
    expect(await screen.findByText('Deployment verification started in the sandbox.')).toBeInTheDocument();
  });

  it('prepares a candidate when preparable and links the package of each release', async () => {
    let prepared = false;
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/release-readiness': () => ({ status: 200, body: readiness(!prepared) }),
      'GET /api/v1/projects/p1/stage-status': stages,
      'GET /api/v1/projects/p1/releases': () => ({ status: 200, body: prepared ? [release('PREPARING', { packageSha256: null }),
        release('SUPERSEDED', { id: 'r0', key: 'SHOP-R0', detail: 'Final release approval: REJECTED' })] : [] }),
      'GET /api/v1/projects/p1/deployment-verifications': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/release-deviations': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects/p1/releases': () => { prepared = true; return { status: 202, body: release('PREPARING') }; },
    });
    renderAt('/projects/p1/release');
    await userEvent.type(await screen.findByLabelText('Version label (optional)'), '1.0.0');
    await userEvent.click(screen.getByRole('button', { name: 'Prepare release' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ label: '1.0.0' }));
    expect(await screen.findByText('SHOP-R1 is being prepared.')).toBeInTheDocument();
    const table = await screen.findByRole('table', { name: 'Releases' });
    expect(within(table).getByText('Final release approval: REJECTED')).toBeInTheDocument();
    expect(within(table).getByRole('link', { name: 'Download' })).toHaveAttribute('href', '/api/v1/releases/r0/package');
  });

  it('is read-only for a viewer', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'RELEASE_READ']),
      'GET /api/v1/projects/p1/release-readiness': () => ({ status: 200, body: readiness(true) }),
      'GET /api/v1/projects/p1/stage-status': stages,
      'GET /api/v1/projects/p1/releases': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/deployment-verifications': () => ({ status: 200, body: [] }),
      'GET /api/v1/projects/p1/release-deviations': () => ({ status: 200, body: [] }),
    });
    renderAt('/projects/p1/release');
    expect(await screen.findByRole('table', { name: 'Release criteria' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Prepare release' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Verify deployment' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Record deviation' })).toBeNull();
    expect(screen.queryByText(/delivered with increment/)).toBeNull();
  });
});
