import { api, apiWithHeaders } from './client';

export type ProjectRole = 'OWNER' | 'CONTRIBUTOR' | 'VIEWER';
export type AutonomyMode = 'AUTONOMOUS' | 'APPROVAL_BASED';
export type RepositoryMode = 'GITHUB' | 'GITLAB' | 'LOCAL';
export type Stage = 'ARCHITECTURE' | 'DEVELOPMENT' | 'TESTING' | 'SECURITY_REVIEW' | 'DOCUMENTATION';

export const STAGES: { key: Stage; label: string }[] = [
  { key: 'ARCHITECTURE', label: 'Architecture' },
  { key: 'DEVELOPMENT', label: 'Development' },
  { key: 'TESTING', label: 'Testing' },
  { key: 'SECURITY_REVIEW', label: 'Security review' },
  { key: 'DOCUMENTATION', label: 'Documentation' },
];

export const STATE_LABELS: Record<string, string> = {
  DRAFT: 'Draft',
  ANALYSIS: 'Analysis',
  CLARIFICATION: 'Clarification',
  BASELINE_PENDING: 'Baseline pending',
  BASELINED: 'Baselined',
  IN_PROGRESS: 'In progress',
  AWAITING_APPROVAL: 'Awaiting approval',
  PAUSED_BLOCKED: 'Paused (blocked)',
  PAUSED_BUDGET: 'Paused (budget)',
  FROZEN: 'Frozen',
  READY_FOR_RELEASE: 'Ready for release',
  RELEASED: 'Released',
  DELIVERED_LIMITED_SCOPE: 'Delivered (limited scope)',
  ARCHIVED: 'Archived',
};

export interface Settings {
  targetScope: Stage[];
  buildCommands: string[];
  testCommands: string[];
  cycleLimit: number;
  version: number;
}

export interface Transfer {
  id: string;
  projectId: string;
  projectKey: string;
  projectName: string;
  fromUser: string;
  fromName: string;
  toUser: string;
  status: string;
  createdAt: string;
}

export interface Project {
  id: string;
  key: string;
  name: string;
  description: string;
  state: string;
  previousState: string | null;
  autonomyMode: AutonomyMode;
  repositoryMode: RepositoryMode;
  ownerId: string;
  ownerName: string;
  archivedAt: string | null;
  createdAt: string;
  updatedAt: string;
  version: number;
  settings: Settings;
  myRole: ProjectRole | null;
  allowedOperations: string[];
  /** Why each other operation is unavailable to this user (NFR-USE-02). */
  unavailableOperations?: Record<string, string>;
  ai: { available: boolean; reason: string | null };
  pendingTransfer: Transfer | null;
}

export interface ProjectListItem {
  id: string;
  key: string;
  name: string;
  state: string;
  autonomyMode: AutonomyMode;
  ownerName: string;
  myRole: ProjectRole | null;
  updatedAt: string;
}

export interface Member {
  userId: string;
  username: string;
  displayName: string;
  active: boolean;
  role: ProjectRole;
  addedAt: string;
}

export interface DirectoryEntry {
  id: string;
  username: string;
  displayName: string;
}

const send = (method: string, body?: unknown, headers: Record<string, string> = {}): RequestInit => ({
  method,
  headers,
  body: body === undefined ? undefined : JSON.stringify(body),
});

export const projectsApi = {
  list: (q: string, includeArchived: boolean, page: number, size: number) =>
    api<{ items: ProjectListItem[]; page: number; size: number; total: number }>(
      `/api/v1/projects?${new URLSearchParams({ q, includeArchived: String(includeArchived), page: String(page), size: String(size) })}`,
    ),
  create: (body: {
    name: string;
    description: string;
    key?: string;
    autonomyMode: AutonomyMode;
    targetScope: Stage[];
    repositoryMode: RepositoryMode;
  }) => api<Project>('/api/v1/projects', send('POST', body)),
  get: async (id: string) => {
    const { data, headers } = await apiWithHeaders<Project>(`/api/v1/projects/${id}`);
    return { project: data, etag: headers.get('ETag') ?? `"${data.version}"` };
  },
  update: (id: string, etag: string, body: Partial<Pick<Project, 'name' | 'description' | 'autonomyMode' | 'repositoryMode'>>) =>
    api<Project>(`/api/v1/projects/${id}`, send('PATCH', body, { 'If-Match': etag })),
  updateSettings: (id: string, version: number, body: Omit<Settings, 'version'>) =>
    api<Settings>(`/api/v1/projects/${id}/settings`, send('PUT', body, { 'If-Match': `"${version}"` })),
  archive: (id: string) => api<Project>(`/api/v1/projects/${id}/archive`, send('POST', {})),
  restore: (id: string) => api<Project>(`/api/v1/projects/${id}/restore`, send('POST', {})),
  remove: (id: string) => api<void>(`/api/v1/projects/${id}`, send('DELETE')),
  members: (id: string) => api<Member[]>(`/api/v1/projects/${id}/members`),
  addMember: (id: string, userId: string, role: ProjectRole) =>
    api<Member>(`/api/v1/projects/${id}/members`, send('POST', { userId, role })),
  changeRole: (id: string, userId: string, role: ProjectRole) =>
    api<Member>(`/api/v1/projects/${id}/members/${userId}`, send('PATCH', { role })),
  removeMember: (id: string, userId: string) => api<void>(`/api/v1/projects/${id}/members/${userId}`, send('DELETE')),
  proposeTransfer: (id: string, toUser: string) =>
    api<Transfer>(`/api/v1/projects/${id}/ownership-transfers`, send('POST', { toUser })),
  incomingTransfers: () => api<Transfer[]>('/api/v1/ownership-transfers/incoming'),
  decideTransfer: (transferId: string, accept: boolean) =>
    api<Transfer>(`/api/v1/ownership-transfers/${transferId}/${accept ? 'accept' : 'decline'}`, send('POST', {})),
  reassign: (id: string, newOwner: string, justification: string) =>
    api<Project>(`/api/v1/admin/projects/${id}/owner`, send('POST', { newOwner, justification })),
  directory: (q: string) => api<DirectoryEntry[]>(`/api/v1/users/directory?${new URLSearchParams({ q })}`),
};
