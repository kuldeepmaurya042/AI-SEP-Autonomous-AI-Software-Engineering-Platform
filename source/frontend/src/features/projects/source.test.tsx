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



const devOps = [...ownerOps, 'SOURCE_READ', 'REPO_IMPORT', 'GIT_COMMIT', 'GIT_PUSH_FEATURE', 'GIT_PUSH_PROTECTED', 'GIT_BRANCH_DELETE'];

const localRepo = (overrides: Record<string, unknown> = {}) => ({
  projectId: 'p1', provider: 'LOCAL', baseUrl: null, authType: 'NONE', appId: null, installationId: null, credentialHint: null,
  connectionStatus: 'VALID', connectionError: null, validatedAt: null, repository: 'Local repository', webUrl: null,
  defaultBranch: 'main', syncStatus: 'READY', syncError: null, syncedAt: '2026-11-06T10:00:00Z', headSha: 'abcdef1234567890',
  currentBranch: 'main', featureBranchPrefix: 'aisep/', configured: true, ...overrides,
});

const branches = [
  { name: 'main', sha: 'abcdef1234567890', protectedBranch: true, feature: false, remote: true, local: true, current: true, defaultBranch: true },
  { name: 'aisep/login', sha: '1234567890abcdef', protectedBranch: false, feature: true, remote: false, local: true, current: false, defaultBranch: false },
];

describe('development section', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('imports a ZIP as a raw upload and browses files and history', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: devOps }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/repository': () => ({ status: 200, body: localRepo() }),
      'POST /api/v1/projects/p1/repository/import\\?kind=ZIP&name=src.zip': () => ({ status: 201, body: { branch: 'main', commitSha: 'feedface00', files: 2 } }),
      'GET /api/v1/projects/p1/repository/branches': () => ({ status: 200, body: branches }),
      'GET /api/v1/projects/p1/files(\\?path=.*)?': (c) => ({ status: 200, body: c.url.includes('path=src')
        ? { ref: null, commit: null, path: 'src', entries: [{ path: 'src/App.java', name: 'App.java', directory: false, size: 13 }] }
        : { ref: null, commit: null, path: '', entries: [{ path: 'src', name: 'src', directory: true, size: 0 },
          { path: 'README.md', name: 'README.md', directory: false, size: 7 }] } }),
      'GET /api/v1/projects/p1/files/content\\?path=src%2FApp.java': () => ({ status: 200, body: { path: 'src/App.java', ref: null, content: 'class App {}\n' } }),
      'GET /api/v1/projects/p1/repository/commits.*': () => ({ status: 200, body: [{ sha: 'abcdef1234567890', subject: 'Import src.zip',
        message: 'Import src.zip\n\nAI-SEP-User: u1', authorName: 'AI-SEP', authorEmail: 'ai-sep@localhost', time: '2026-11-06T10:00:00Z' }] }),
    });
    renderAt('/projects/p1/development');
    expect(await screen.findByText('Local repository', { selector: 'h3' })).toBeInTheDocument();
    expect(screen.getByText('Ready')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Download source (ZIP)' })).toHaveAttribute('href', '/api/v1/projects/p1/repository/archive');

    const file = new File(['PK'], 'src.zip', { type: 'application/zip' });
    await userEvent.upload(screen.getByLabelText('Archive file'), file);
    await userEvent.click(screen.getByRole('button', { name: 'Import' }));
    expect(await screen.findByText(/Imported 2 file\(s\) into main/)).toBeInTheDocument();
    const upload = calls.find((c) => c.method === 'POST')!;
    expect(upload.headers.get('Content-Type')).toBe('application/octet-stream');
    expect(upload.body).toBe(file);

    await userEvent.click(await screen.findByRole('button', { name: 'src/' }));
    await userEvent.click(await screen.findByRole('button', { name: 'App.java' }));
    expect(await screen.findByLabelText('File content')).toHaveTextContent('class App {}');

    await userEvent.click(screen.getByRole('tab', { name: 'History' }));
    expect(await screen.findByText('Import src.zip')).toBeInTheDocument();
    await userEvent.click(screen.getByText('Import src.zip'));
    expect(await screen.findByText(/AI-SEP-User: u1/)).toBeInTheDocument();
  });

  it('connects GitHub with a write-only secret and links the chosen repository', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ repositoryMode: 'GITHUB', allowedOperations: [...ownerOps, 'SOURCE_READ', 'REPO_CONFIGURE'] }),
        headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/repository': () => ({ status: 200, body: localRepo({ provider: 'GITHUB', authType: '', connectionStatus: 'UNVERIFIED',
        repository: null, syncStatus: 'NOT_SYNCED', configured: false, defaultBranch: null, currentBranch: null, headSha: null, syncedAt: null }) }),
      'PUT /api/v1/projects/p1/repository/connection': () => ({ status: 200, body: { repositories: [
        { ref: 'acme/shop', name: 'acme/shop', webUrl: null, defaultBranch: 'main' }], repository: localRepo({ provider: 'GITHUB' }) } }),
      'PUT /api/v1/projects/p1/repository': () => ({ status: 200, body: localRepo({ provider: 'GITHUB', syncStatus: 'SYNCING' }) }),
    });
    renderAt('/projects/p1/development');
    expect(await screen.findByText('GitHub', { selector: 'h3' })).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('App ID'), '123');
    await userEvent.type(screen.getByLabelText('Installation ID'), '42');
    await userEvent.type(screen.getByLabelText('App private key (PEM)'), 'KEY');
    await userEvent.click(screen.getByRole('button', { name: 'Check and save' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Use this repository' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(2));
    expect(calls.find((c) => c.method === 'PUT')!.body).toEqual({ baseUrl: 'https://github.com', authType: 'GITHUB_APP', appId: '123',
      installationId: '42', secret: 'KEY' });
    expect(calls.filter((c) => c.method === 'PUT')[1]!.body).toEqual({ repository: 'acme/shop' });
    expect((screen.getByLabelText('App private key (PEM)') as HTMLTextAreaElement).value).toBe('');
  });

  it('offers to request an authorization when a push needs one', async () => {
    const calls = stubApi({
      'GET /api/v1/auth/me': me,
      'GET /api/v1/projects/p1': () => ({ status: 200, body: project({ state: 'IN_PROGRESS', allowedOperations: devOps }), headers: { ETag: '"4"' } }),
      'GET /api/v1/projects/p1/repository': () => ({ status: 200, body: localRepo() }),
      'GET /api/v1/projects/p1/repository/branches': () => ({ status: 200, body: branches }),
      'GET /api/v1/projects/p1/files.*': () => ({ status: 200, body: { ref: null, commit: null, path: '', entries: [] } }),
      'POST /api/v1/projects/p1/repository/push': () => ({ status: 403, body: { status: 403, code: 'AUTHORIZATION_REQUIRED',
        detail: 'This needs an approved destructive-operation authorization (GIT_PUSH_PROTECTED for main). Request one under Approvals.' } }),
      'POST /api/v1/projects/p1/destructive-authorizations': () => ({ status: 201, body: { id: 'a1' } }),
    });
    renderAt('/projects/p1/development');
    await userEvent.click(await screen.findByRole('tab', { name: 'Branches' }));
    const mainRow = (await screen.findAllByRole('row')).find((r) => r.textContent?.startsWith('main'))!;
    await userEvent.click(within(mainRow).getByRole('button', { name: 'Push' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('GIT_PUSH_PROTECTED on main');
    await userEvent.type(within(dialog).getByLabelText(/Why is this needed/), 'Release hotfix');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Request authorization' }));
    expect(await within(dialog).findByText(/Requested/)).toBeInTheDocument();
    expect(calls.find((c) => c.url.endsWith('/destructive-authorizations'))!.body).toEqual({ operation: 'GIT_PUSH_PROTECTED',
      target: 'main', reason: 'Release hotfix' });
  });
});
