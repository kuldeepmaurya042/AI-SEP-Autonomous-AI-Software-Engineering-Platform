import { api } from './client';

export type Checkpoint =
  | 'REQUIREMENT_BASELINE'
  | 'ARCHITECTURE'
  | 'DEVELOPMENT_PLAN'
  | 'DEVELOPMENT_COMPLETION'
  | 'TESTING_COMPLETION'
  | 'FINAL_RELEASE';

export const CHECKPOINT_LABELS: Record<Checkpoint, string> = {
  REQUIREMENT_BASELINE: 'Requirement baseline',
  ARCHITECTURE: 'Architecture',
  DEVELOPMENT_PLAN: 'Development plan',
  DEVELOPMENT_COMPLETION: 'Development completion',
  TESTING_COMPLETION: 'Testing completion',
  FINAL_RELEASE: 'Final release',
};

/** A release deliverable document awaiting or given the Owner's decision (FR-DGN-011); not a workflow checkpoint. */
export const DELIVERABLE = 'DOCUMENT_DELIVERABLE';

export function checkpointLabel(c: string): string {
  return c === DELIVERABLE ? 'Document deliverable' : CHECKPOINT_LABELS[c as Checkpoint] ?? c;
}

export interface Approval {
  id: string;
  projectId: string;
  checkpoint: Checkpoint | typeof DELIVERABLE;
  artifactType: string;
  artifactId: string;
  artifactHash: string;
  summary: string;
  requestedBy: string | null;
  requestedAt: string;
  decision: 'PENDING' | 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED' | 'SUPERSEDED';
  decidedBy: string | null;
  deciderRole: string | null;
  decisionType: 'OWNER' | 'ADMIN_OVERRIDE' | null;
  comment: string | null;
  decidedAt: string | null;
}

export interface CheckpointStatus {
  checkpoint: Checkpoint;
  required: boolean;
  mandatoryAllModes: boolean;
  latest: Approval | null;
}

export interface Authorization {
  id: string;
  projectId: string;
  operation: string;
  target: string;
  reason: string;
  requestedBy: string;
  requestedAt: string;
  status: 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'USED' | 'EXPIRED';
  approvedBy: string | null;
  approvedAt: string | null;
  expiresAt: string | null;
  usedAt: string | null;
}

export type Scope = 'REQ_DOCS' | 'SOURCE_CODE';
export const SCOPE_LABELS: Record<Scope, string> = { REQ_DOCS: 'Requirements & documents', SOURCE_CODE: 'Source code' };

export interface ScopeStatus {
  scope: Scope;
  status: 'NONE' | 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'REVOKED';
  optInId: string | null;
  disclosureVersion: number | null;
  requestedAt: string | null;
  decidedAt: string | null;
  comment: string | null;
}

export interface Disclosure {
  version: number;
  text: string;
  providerMode: string;
  publishedAt: string;
}

export interface OptInRequest {
  id: string;
  projectId: string;
  projectKey: string;
  projectName: string;
  scope: Scope;
  status: ScopeStatus['status'];
  disclosureVersion: number;
  requestedAt: string;
  decidedAt: string | null;
  comment: string | null;
}

const post = (body: unknown = {}): RequestInit => ({ method: 'POST', body: JSON.stringify(body) });

export const governanceApi = {
  approvals: (projectId: string) =>
    api<{ checkpoints: CheckpointStatus[]; history: Approval[] }>(`/api/v1/projects/${projectId}/approvals`),
  decide: (approvalId: string, decision: 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED', comment: string) =>
    api<Approval>(`/api/v1/approvals/${approvalId}/decision`, post({ decision, comment: comment || null })),
  authorizations: (projectId: string) => api<Authorization[]>(`/api/v1/projects/${projectId}/destructive-authorizations`),
  requestAuthorization: (projectId: string, operation: string, target: string | null, reason: string) =>
    api<Authorization>(`/api/v1/projects/${projectId}/destructive-authorizations`, post({ operation, target, reason })),
  decideAuthorization: (id: string, approve: boolean) =>
    api<Authorization>(`/api/v1/destructive-authorizations/${id}/${approve ? 'approve' : 'reject'}`, post()),
  optIns: (projectId: string) =>
    api<{ scopes: ScopeStatus[]; currentDisclosure: Disclosure }>(`/api/v1/projects/${projectId}/optins`),
  requestOptIn: (projectId: string, scope: Scope, disclosureVersion: number) =>
    api<ScopeStatus>(`/api/v1/projects/${projectId}/optins/${scope}/request`, post({ disclosureVersion })),
  optInRequests: (status?: string) =>
    api<OptInRequest[]>(`/api/v1/admin/optin-requests${status ? `?status=${status}` : ''}`),
  approveOptIn: (id: string, disclosureVersion: number, comment: string) =>
    api<ScopeStatus>(`/api/v1/admin/optin-requests/${id}/approve`, post({ disclosureVersion, comment: comment || null })),
  rejectOptIn: (id: string, comment: string) => api<ScopeStatus>(`/api/v1/admin/optin-requests/${id}/reject`, post({ comment })),
  revokeOptIn: (id: string, comment: string) => api<ScopeStatus>(`/api/v1/admin/optin-requests/${id}/revoke`, post({ comment })),
  disclosures: () => api<Disclosure[]>('/api/v1/admin/disclosures'),
  publishDisclosure: (text: string, providerMode: string) => api<Disclosure>('/api/v1/admin/disclosures', post({ text, providerMode })),
  policies: () => api<Record<Checkpoint, boolean>>('/api/v1/admin/approval-policies'),
  setPolicy: (checkpoint: Checkpoint, mandatoryAllModes: boolean) =>
    api<Record<Checkpoint, boolean>>(`/api/v1/admin/approval-policies/${checkpoint}`, { method: 'PUT', body: JSON.stringify({ mandatoryAllModes }) }),
};
