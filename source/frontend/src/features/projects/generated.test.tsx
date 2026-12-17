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



const docOps = [...ownerOps, 'GENERATED_DOCUMENT_READ', 'DOCUMENT_GENERATE', 'TRACEABILITY_READ', 'TRACE_LINK_MANAGE'];
const proj = (ops = docOps) => () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: ops }),
  headers: { ETag: '"4"' } });

const types = () => ({ status: 200, body: [
  { type: 'SRS', abbreviation: 'SRS', title: 'Software Requirements Specification', capabilities: ['Architect', 'Documentation'],
    allowed: true, formats: ['DOCX', 'PDF'], sections: [
      { key: 'introduction', title: 'Introduction', datasets: ['project.overview'], prose: false, appendix: false },
      { key: 'overview', title: 'Overall description', datasets: ['project.overview', 'requirements.summary'], prose: true, appendix: false }] },
  { type: 'TEST_PLAN', abbreviation: 'STP', title: 'Software Test Plan', capabilities: ['Documentation', 'Tester'], allowed: false,
    formats: ['DOCX'], sections: [] },
] });
const srs = (status: string, extra: Record<string, unknown> = {}) => ({ id: 'd1', type: 'SRS', documentNumber: 'SHOP-SRS-001',
  title: 'Software Requirements Specification', currentVersion: 1, status, missingEvidence: status === 'INCOMPLETE' ? 2 : 0,
  reviewReason: null, baselineNo: 1, commitSha: 'abcdef0123456789', jobId: 'j1', updatedAt: '2026-11-11T10:00:00Z', ...extra });
const version = (status: string) => ({ id: 'v1', documentId: 'd1', versionNo: 1, status, missingEvidence: status === 'INCOMPLETE' ? 1 : 0,
  reviewReason: null, ownerRole: 'Architect', changeNote: 'First version', createdAt: '2026-11-11T10:00:00Z',
  completedAt: '2026-11-11T10:01:00Z', baselineNo: 1, commitSha: 'abcdef0123456789', evidence: ['run:1'], adrs: ['ADR-001'],
  inputs: {}, renderDetail: '', formats: ['DOCX', 'PDF'], jobId: 'j1', approvalId: null,
  files: [{ id: 'f1', format: 'PDF', fileName: 'SHOP-SRS-001-v1.pdf', contentType: 'application/pdf', sha256: 'x', sizeBytes: 2048 }],
  gaps: status === 'INCOMPLETE' ? [{ section: '4 Non-functional requirements', records: 'Non-functional requirements',
    reason: 'There is no approved requirement baseline.' }] : [] });

describe('generated documents section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists the types, generates the allowed ones and shows gaps and files', async () => {
    let generated = false;
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/document-types': types,
      'GET /api/v1/projects/p1/generated-documents': () => ({ status: 200, body: generated ? [srs('INCOMPLETE')] : [] }),
      'POST /api/v1/projects/p1/generated-documents': () => { generated = true; return { status: 202, body: { documentId: 'd1',
        versionId: 'v1', versionNo: 1, jobId: 'j1' } }; },
      'GET /api/v1/generated-documents/d1': () => ({ status: 200, body: { id: 'd1', type: 'SRS', documentNumber: 'SHOP-SRS-001',
        title: 'Software Requirements Specification', currentVersion: 1, versions: [version('INCOMPLETE')] } }),
      'GET /api/v1/generated-documents/d1/versions/1': () => ({ status: 200, body: version('INCOMPLETE') }),
      'GET /api/v1/projects/p1/document-narrative\\?type=SRS': () => ({ status: 200, body: [] }),
    });
    renderAt('/projects/p1/generated');
    const table = await screen.findByRole('table', { name: 'Document types' });
    expect(await within(table).findByText(/Software Test Plan/)).toBeInTheDocument();
    // Only the types the user's capability allows offer generation.
    expect(within(table).getAllByRole('button', { name: 'Generate' })).toHaveLength(1);
    await userEvent.click(within(table).getByRole('button', { name: 'Generate' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ type: 'SRS', changeNote: null }));
    expect(await within(table).findByText(/Incomplete — evidence missing \(2 gaps\)/)).toBeInTheDocument();
    await userEvent.click(within(table).getByRole('button', { name: 'Open' }));
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(/There is no approved requirement baseline/)).toBeInTheDocument();
    expect(within(dialog).getByRole('link', { name: 'SHOP-SRS-001-v1.pdf' })).toHaveAttribute('href',
      '/api/v1/generated-documents/d1/versions/1/download?file=SHOP-SRS-001-v1.pdf');
    expect(within(dialog).queryByRole('button', { name: 'Submit for approval' })).toBeNull();
  });

  it('saves narrative from named records and submits a complete deliverable', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/document-types': types,
      'GET /api/v1/projects/p1/generated-documents': () => ({ status: 200, body: [srs('COMPLETE')] }),
      'GET /api/v1/generated-documents/d1': () => ({ status: 200, body: { id: 'd1', type: 'SRS', documentNumber: 'SHOP-SRS-001',
        title: 'Software Requirements Specification', currentVersion: 1, versions: [version('COMPLETE')] } }),
      'GET /api/v1/generated-documents/d1/versions/1': () => ({ status: 200, body: version('COMPLETE') }),
      'GET /api/v1/projects/p1/document-narrative\\?type=SRS': () => ({ status: 200, body: [] }),
      'PUT /api/v1/projects/p1/document-narrative': (c) => ({ status: 200, body: { id: 'n1', section: 'overview',
        text: (c.body as { text: string }).text, sources: ['requirements.summary'], agent: false, createdAt: '2026-11-11T10:00:00Z' } }),
      'POST /api/v1/generated-documents/d1/submit': () => ({ status: 200, body: { ...version('PENDING_APPROVAL') } }),
    });
    renderAt('/projects/p1/generated');
    const table = await screen.findByRole('table', { name: 'Document types' });
    await userEvent.click(await within(table).findByRole('button', { name: 'Open' }));
    const dialog = await screen.findByRole('dialog');
    const narrative = await within(dialog).findByRole('region', { name: 'Narrative' });
    const save = within(narrative).getByRole('button', { name: 'Save narrative' });
    await userEvent.type(within(narrative).getByLabelText('Text'), 'The shop sells coffee.');
    expect(save).toBeDisabled();
    await userEvent.click(within(narrative).getByLabelText('requirements.summary'));
    await userEvent.click(save);
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')?.body).toEqual({ type: 'SRS', section: 'overview',
      text: 'The shop sells coffee.', sources: ['requirements.summary'], replacing: null }));
    expect(await within(narrative).findByText(/Regenerate the document to include it/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Submit for approval' }));
    expect(await within(dialog).findByText(/Submitted for the Owner/)).toBeInTheDocument();
  });

  it('shows a document flagged for review with the reason', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'GENERATED_DOCUMENT_READ']),
      'GET /api/v1/projects/p1/document-types': types,
      'GET /api/v1/projects/p1/generated-documents': () => ({ status: 200, body: [srs('REVIEW_REQUIRED', {
        reviewReason: 'Inputs changed since this version was generated: scm.repository' })] }),
    });
    renderAt('/projects/p1/generated');
    expect(await screen.findByText(/Review required — inputs changed/)).toBeInTheDocument();
    expect(screen.getByText(/scm.repository/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Generate/ })).toBeNull();
  });
});

const matrix = () => ({ status: 200, body: { version: 'x', coverage: { requirements: 2, withDesign: 1, withTasks: 0, withCommits: 0,
  withTests: 1, passing: 1, withDocuments: 2, links: 5 }, rows: [
  { requirement: 'FR-001', type: 'Functional', text: 'Search', design: ['ADR-001 Monolith'], tasks: [], commits: [],
    testCases: ['TC-0001 Search'], results: ['TC-0001 PASS'], defects: [], findings: [], documents: ['SHOP-SRS-001 v1'] },
  { requirement: 'FR-002', type: 'Functional', text: 'Order', design: [], tasks: [], commits: [], testCases: [], results: [],
    defects: [], findings: [], documents: [] }] } });
const links = (extra: unknown[] = []) => ({ status: 200, body: [
  { id: 'l1', fromType: 'TEST_CASE', fromId: 'TC-0001', toType: 'REQUIREMENT', toId: 'FR-001', linkType: 'VERIFIES', origin: 'DERIVED',
    label: '', createdBy: null }, ...extra] });

describe('traceability section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the matrix and coverage, exports, and manages manual links only', async () => {
    let added = false;
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj(),
      'GET /api/v1/projects/p1/rtm': matrix,
      'GET /api/v1/projects/p1/trace-links': () => links(added ? [{ id: 'l2', fromType: 'RELEASE', fromId: 'R-1',
        toType: 'REQUIREMENT', toId: 'FR-002', linkType: 'DELIVERS', origin: 'MANUAL', label: '', createdBy: 'u1' }] : []),
      'POST /api/v1/projects/p1/trace-links': () => { added = true; return { status: 201, body: {} }; },
      'DELETE /api/v1/trace-links/l2': () => ({ status: 204 }),
    });
    renderAt('/projects/p1/traceability');
    const rtm = await screen.findByRole('table', { name: 'Requirements traceability matrix' });
    expect(within(rtm).getByText('TC-0001 PASS')).toBeInTheDocument();
    expect(screen.getByLabelText('Coverage')).toHaveTextContent('1 all passing');
    expect(screen.getByRole('link', { name: 'CSV' })).toHaveAttribute('href', '/api/v1/projects/p1/rtm?format=csv');
    const linkTable = await screen.findByRole('table', { name: 'Trace links' });
    expect(within(linkTable).queryByRole('button', { name: 'Remove' })).toBeNull();
    const form = screen.getByRole('form', { name: 'Add a link' });
    await userEvent.type(within(form).getByLabelText('From ID'), 'R-1');
    await userEvent.type(within(form).getByLabelText('To ID'), 'FR-002');
    await userEvent.clear(within(form).getByLabelText('Link type'));
    await userEvent.type(within(form).getByLabelText('Link type'), 'DELIVERS');
    await userEvent.click(within(form).getByRole('button', { name: 'Add link' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ fromType: 'RELEASE', fromId: 'R-1',
      toType: 'REQUIREMENT', toId: 'FR-002', linkType: 'DELIVERS', label: '' }));
    await userEvent.click(await within(linkTable).findByRole('button', { name: 'Remove' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
  });

  it('says when there is nothing to trace and hides link controls from viewers', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': proj([...ownerOps, 'TRACEABILITY_READ']),
      'GET /api/v1/projects/p1/rtm': () => ({ status: 200, body: { version: 'x', rows: [], coverage: { requirements: 0, withDesign: 0,
        withTasks: 0, withCommits: 0, withTests: 0, passing: 0, withDocuments: 0, links: 0 } } }),
      'GET /api/v1/projects/p1/trace-links': () => ({ status: 200, body: [] }),
    });
    renderAt('/projects/p1/traceability');
    expect(await screen.findByText(/no approved requirement baseline to trace/)).toBeInTheDocument();
    expect(screen.queryByRole('form', { name: 'Add a link' })).toBeNull();
  });
});
