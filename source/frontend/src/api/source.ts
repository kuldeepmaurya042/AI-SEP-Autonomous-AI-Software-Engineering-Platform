import { api, ApiError } from './client';

export interface RepositoryInfo {
  projectId: string;
  provider: 'LOCAL' | 'GITHUB' | 'GITLAB';
  baseUrl: string | null;
  authType: string;
  appId: string | null;
  installationId: string | null;
  credentialHint: string | null;
  connectionStatus: 'UNVERIFIED' | 'VALID' | 'INVALID';
  connectionError: string | null;
  validatedAt: string | null;
  repository: string | null;
  webUrl: string | null;
  defaultBranch: string | null;
  syncStatus: 'NOT_SYNCED' | 'SYNCING' | 'READY' | 'FAILED';
  syncError: string | null;
  syncedAt: string | null;
  headSha: string | null;
  currentBranch: string | null;
  featureBranchPrefix: string;
  configured: boolean;
}

export interface RepositoryOption {
  ref: string;
  name: string;
  webUrl: string | null;
  defaultBranch: string;
}

export interface Branch {
  name: string;
  sha: string | null;
  protectedBranch: boolean;
  feature: boolean;
  remote: boolean;
  local: boolean;
  current: boolean;
  defaultBranch: boolean;
}

export interface Commit {
  sha: string;
  subject: string;
  message: string;
  authorName: string;
  authorEmail: string;
  time: string;
}

export interface FileEntry {
  path: string;
  name: string;
  directory: boolean;
  size: number;
}

export interface FileListing {
  ref: string | null;
  commit: string | null;
  path: string;
  entries: FileEntry[];
}

export interface WorkspaceStatus {
  branch: string | null;
  headSha: string | null;
  changes: { path: string; change: string }[];
}

export interface PullRequest {
  id: string;
  number: number;
  url: string;
  title: string;
  sourceBranch: string;
  targetBranch: string;
  headSha: string;
  createdAt: string;
}

export interface ScmOperation {
  id: string;
  userId: string;
  jobId: string | null;
  operation: string;
  branch: string | null;
  commitSha: string | null;
  result: 'SUCCESS' | 'DENIED' | 'FAILURE';
  detail: string;
  createdAt: string;
}

export interface ConnectionInput {
  baseUrl: string;
  authType: string;
  appId?: string;
  installationId?: string;
  secret?: string;
}

const json = (body: unknown) => JSON.stringify(body);
const q = (params: Record<string, string | null | undefined>) => {
  const s = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => {
    if (v) s.set(k, v);
  });
  const t = s.toString();
  return t ? `?${t}` : '';
};

export const sourceApi = {
  repository: (projectId: string) => api<RepositoryInfo>(`/api/v1/projects/${projectId}/repository`),
  connect: (projectId: string, input: ConnectionInput) =>
    api<{ repositories: RepositoryOption[]; repository: RepositoryInfo }>(`/api/v1/projects/${projectId}/repository/connection`, {
      method: 'PUT',
      body: json(input),
    }),
  validate: (projectId: string) =>
    api<{ repositories: RepositoryOption[]; repository: RepositoryInfo }>(`/api/v1/projects/${projectId}/repository/validate`, {
      method: 'POST',
    }),
  link: (projectId: string, repository: string) =>
    api<RepositoryInfo>(`/api/v1/projects/${projectId}/repository`, { method: 'PUT', body: json({ repository }) }),
  sync: (projectId: string) => api<RepositoryInfo>(`/api/v1/projects/${projectId}/repository/sync`, { method: 'POST' }),
  importArchive: (projectId: string, kind: 'ZIP' | 'ARCHIVE', file: File) =>
    api<{ branch: string; commitSha: string; files: number }>(
      `/api/v1/projects/${projectId}/repository/import${q({ kind, name: file.name })}`,
      { method: 'POST', body: file, headers: { 'Content-Type': 'application/octet-stream' } },
    ),
  branches: (projectId: string) => api<Branch[]>(`/api/v1/projects/${projectId}/repository/branches`),
  createBranch: (projectId: string, name: string, from: string | null) =>
    api<{ name: string }>(`/api/v1/projects/${projectId}/repository/branches`, { method: 'POST', body: json({ name, from }) }),
  deleteBranch: (projectId: string, name: string) =>
    api<void>(`/api/v1/projects/${projectId}/repository/branches${q({ name })}`, { method: 'DELETE' }),
  push: (projectId: string, branch: string, force: boolean) =>
    api<{ ok: boolean; status: string; sha: string }>(`/api/v1/projects/${projectId}/repository/push`, {
      method: 'POST',
      body: json({ branch, force }),
    }),
  commits: (projectId: string, ref: string | null) =>
    api<Commit[]>(`/api/v1/projects/${projectId}/repository/commits${q({ ref, limit: '50' })}`),
  status: (projectId: string) => api<WorkspaceStatus>(`/api/v1/projects/${projectId}/repository/status`),
  pullRequests: (projectId: string) => api<PullRequest[]>(`/api/v1/projects/${projectId}/repository/pull-requests`),
  operations: (projectId: string) => api<ScmOperation[]>(`/api/v1/projects/${projectId}/repository/operations`),
  files: (projectId: string, path: string, ref: string | null) =>
    api<FileListing>(`/api/v1/projects/${projectId}/files${q({ path, ref })}`),
  content: (projectId: string, path: string, ref: string | null) =>
    api<{ path: string; ref: string | null; content: string }>(`/api/v1/projects/${projectId}/files/content${q({ path, ref })}`),
  archiveUrl: (projectId: string, ref: string | null) => `/api/v1/projects/${projectId}/repository/archive${q({ ref })}`,
};

/** True when the server refused because a destructive-operation authorization is missing. */
export function needsAuthorization(error: unknown): boolean {
  return error instanceof ApiError && error.problem.code === 'AUTHORIZATION_REQUIRED';
}

/** The operation and target named by an AUTHORIZATION_REQUIRED refusal, e.g. "(GIT_FORCE_PUSH for aisep/x)". */
export function missingAuthorization(error: unknown): { op: string; target: string } | null {
  if (!needsAuthorization(error)) return null;
  const m = /\((GIT_[A-Z_]+) for (.+?)\)/.exec((error as ApiError).problem.detail ?? '');
  return m ? { op: m[1]!, target: m[2]! } : null;
}

export const PROVIDER_LABELS: Record<string, string> = { LOCAL: 'Local repository', GITHUB: 'GitHub', GITLAB: 'GitLab' };
