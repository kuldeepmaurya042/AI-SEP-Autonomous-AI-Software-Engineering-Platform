import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../../app/App';

/** WCAG 2.1 A/AA checks with axe-core; colour contrast needs a real browser and is checked in the browser smoke. */
async function expectAccessible(container: HTMLElement) {
  const result = await axe.run(container, {
    runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] },
    rules: { 'color-contrast': { enabled: false } },
  });
  expect(result.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
}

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



const version = {
  id: 'v1', documentId: 'd1', versionNo: 1, originalFilename: 'requirements.pdf', extension: 'pdf', detectedType: 'application/pdf',
  sha256: 'a'.repeat(64), sizeBytes: 13415, scanStatus: 'CLEAN', scanDetail: 'stream: OK', parseStatus: 'OK', parseDetail: null,
  jobId: 'j1', uploadedBy: 'u1', createdAt: '2026-10-31T10:00:00Z',
};
const doc = { id: 'd1', projectId: 'p1', logicalName: 'requirements.pdf', currentVersion: 1, createdAt: '2026-10-31T10:00:00Z',
  updatedAt: '2026-10-31T10:00:00Z', current: version };
const withDocs = (ops: string[]) => () => ({ status: 200, body: project({ allowedOperations: [...ownerOps, ...ops] }), headers: { ETag: '"4"' } });

describe('Documents section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists documents and shows extracted fragments with references and OCR confidence', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withDocs(['DOCUMENT_READ', 'DOCUMENT_UPLOAD']),
      'GET /api/v1/projects/p1/documents': () => ({ status: 200, body: [doc] }),
      'GET /api/v1/documents/d1/versions': () => ({ status: 200, body: [version] }),
      'GET /api/v1/documents/d1/versions/1/fragments': () => ({ status: 200, body: [
        { seq: 1, kind: 'TEXT', content: 'REQ-1 Register customers', ref: { page: 1 }, confidence: null, lowConfidence: false, partial: false },
        { seq: 2, kind: 'OCR', content: 'REQ-9 Archive invoices', ref: { page: 3 }, confidence: 41.2, lowConfidence: true, partial: false },
      ] }),
    });
    renderAt('/projects/p1/documents');
    expect(await screen.findByText('Parsed')).toBeInTheDocument();
    expect(screen.getByText('Scanned, clean')).toBeInTheDocument();
    expect(screen.getByText('13.1 KB')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'requirements.pdf' }));
    expect(await screen.findByText('REQ-9 Archive invoices')).toBeInTheDocument();
    expect(screen.getByText('page 3')).toBeInTheDocument();
    expect(screen.getByText('OCR confidence 41% (low)')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Download' })).toHaveAttribute('href', '/api/v1/documents/d1/versions/1/original');
  });

  it('uploads a file as multipart form data and shows a refusal from the server', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withDocs(['DOCUMENT_READ', 'DOCUMENT_UPLOAD']),
      'GET /api/v1/projects/p1/documents': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects/p1/documents': () => ({ status: 422, body: { status: 422, code: 'TYPE_MISMATCH',
        detail: 'The file content does not match its extension.' } }),
    });
    renderAt('/projects/p1/documents');
    expect(await screen.findByText('No documents yet.')).toBeInTheDocument();
    const file = new File(['%PDF-1.7'], 'report.docx', { type: 'application/octet-stream' });
    await userEvent.upload(screen.getByLabelText('Document file'), file);
    expect(await screen.findByRole('list', { name: 'Files not added' }))
      .toHaveTextContent('report.docx: The file content does not match its extension.');
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toBeInstanceOf(FormData);
    expect((post.body as FormData).get('file')).toBeInstanceOf(File);
    expect(post.headers.get('Content-Type')).toBeNull();
    expect(post.headers.get('X-XSRF-TOKEN')).toBeNull();
  });

  it('uploads several files one by one; a refused file is reported and the others are added (ERR-12)', async () => {
    let posts = 0;
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withDocs(['DOCUMENT_READ', 'DOCUMENT_UPLOAD']),
      'GET /api/v1/projects/p1/documents': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects/p1/documents': () => (++posts === 1
        ? { status: 422, body: { status: 422, code: 'TYPE_MISMATCH', detail: 'The file content does not match its extension.' } }
        : { status: 201, body: version }),
    });
    renderAt('/projects/p1/documents');
    expect(await screen.findByText('No documents yet.')).toBeInTheDocument();
    await userEvent.upload(screen.getByLabelText('Document file'), [
      new File(['%PDF-1.7'], 'report.docx', { type: 'application/octet-stream' }),
      new File(['# Scope'], 'scope.md', { type: 'text/markdown' }),
    ]);
    const list = await screen.findByRole('list', { name: 'Files not added' });
    expect(list).toHaveTextContent('report.docx: The file content does not match its extension.');
    expect(list).not.toHaveTextContent('scope.md');
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(2);
    await expectAccessible(document.body);
  });

  it('saves typed Markdown and previews it without rendering raw HTML', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withDocs(['DOCUMENT_READ', 'DOCUMENT_UPLOAD']),
      'GET /api/v1/projects/p1/documents': () => ({ status: 200, body: [] }),
      'POST /api/v1/projects/p1/documents/text': () => ({ status: 201, body: { ...version, originalFilename: 'Scope.md' } }),
    });
    renderAt('/projects/p1/documents');
    await userEvent.click(await screen.findByRole('button', { name: 'Write requirements' }));
    await userEvent.type(screen.getByLabelText(/Title/), 'Scope');
    await userEvent.type(screen.getByLabelText('Markdown'), '# Heading{enter}<img src=x onerror=alert(1)>');
    await userEvent.click(screen.getByRole('tab', { name: 'Preview' }));
    const preview = screen.getByTestId('markdown-preview');
    expect(preview.querySelector('h1')).toHaveTextContent('Heading');
    expect(preview.querySelector('img')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ title: 'Scope', markdown: '# Heading\n<img src=x onerror=alert(1)>', documentId: null });
  });

  it('hides upload controls from viewers', async () => {
    stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': withDocs(['DOCUMENT_READ']),
      'GET /api/v1/projects/p1/documents': () => ({ status: 200, body: [doc] }),
    });
    renderAt('/projects/p1/documents');
    expect(await screen.findByText('requirements.pdf')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Upload document' })).toBeNull();
    expect(screen.queryByRole('button', { name: /New version/ })).toBeNull();
  });
});
