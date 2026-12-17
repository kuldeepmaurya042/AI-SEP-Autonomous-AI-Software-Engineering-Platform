import { api } from './client';

export type DefectStatus = 'NEW' | 'ASSIGNED' | 'IN_PROGRESS' | 'FIXED' | 'RETEST' | 'CLOSED' | 'REOPENED' | 'REJECTED'
  | 'DEFERRED' | 'ACCEPTED_RISK';
export type Severity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW' | 'INFORMATIONAL';

export const SEVERITIES: Severity[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFORMATIONAL'];
export const DEFECT_STATUSES: DefectStatus[] = ['NEW', 'ASSIGNED', 'IN_PROGRESS', 'FIXED', 'RETEST', 'CLOSED', 'REOPENED',
  'REJECTED', 'DEFERRED', 'ACCEPTED_RISK'];

export interface Defect {
  id: string;
  projectId: string;
  defectKey: string;
  title: string;
  description: string;
  severity: Severity;
  status: DefectStatus;
  stepsToReproduce: string;
  expected: string;
  actual: string;
  environment: string;
  source: 'TEST_EXECUTION' | 'MANUAL' | 'SECURITY_FINDING';
  assigneeId: string | null;
  fixCommit: string | null;
  fixedAt: string | null;
  createdBy: string;
  agentSessionId: string | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface DefectLink { id: string; linkType: string; target: string; label: string; createdAt: string }
export interface DefectTransition {
  id: string;
  from: DefectStatus | null;
  to: DefectStatus;
  actorId: string | null;
  actorKind: 'HUMAN' | 'AGENT' | 'SYSTEM';
  agentRole: string | null;
  comment: string;
  evidence: Record<string, string>;
  at: string;
}
export interface OwnerRequest {
  id: string;
  targetStatus: 'DEFERRED' | 'ACCEPTED_RISK';
  justification: string;
  requestedBy: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN';
  decisionComment: string | null;
  createdAt: string;
}
/** A transition the user may take (request=false) or propose to the Owner (request=true). */
export interface Available {
  to: DefectStatus;
  needs: 'NOTHING' | 'ASSIGNEE' | 'COMMENT' | 'JUSTIFICATION' | 'FIX_COMMIT' | 'BUILD_WITH_FIX' | 'PASSING_RETEST' | 'FAILING_RETEST';
  request: boolean;
}
export interface DefectDetail {
  defect: Defect;
  links: DefectLink[];
  history: DefectTransition[];
  requests: OwnerRequest[];
  available: Available[];
  retestCandidates: { id: string; caseKey: string; status: 'PASS' | 'FAIL'; label: string; environment: string; executedAt: string }[];
}
export interface NewDefect {
  title?: string;
  description?: string;
  severity: Severity;
  stepsToReproduce?: string;
  expected?: string;
  actual?: string;
  environment?: string;
  requirementKeys?: string[];
  executionId?: string;
}
export interface Filter { status?: string[]; severity?: string[]; q?: string }

function query(f: Filter): string {
  const p = new URLSearchParams();
  f.status?.forEach((s) => p.append('status', s));
  f.severity?.forEach((s) => p.append('severity', s));
  if (f.q) p.set('q', f.q);
  return p.toString();
}

const post = (body: unknown) => ({ method: 'POST', body: JSON.stringify(body) });

export const defectsApi = {
  list: (p: string, f: Filter = {}) => api<Defect[]>(`/api/v1/projects/${p}/defects?${query(f)}`),
  create: (p: string, body: NewDefect) => api<Defect>(`/api/v1/projects/${p}/defects`, post(body)),
  detail: (id: string) => api<DefectDetail>(`/api/v1/defects/${id}`),
  transition: (id: string, body: { to: string; comment?: string; assigneeId?: string; fixCommit?: string; executionId?: string }) =>
    api<{ status: DefectStatus; pendingOwner: boolean }>(`/api/v1/defects/${id}/transitions`, post(body)),
  decide: (id: string, approve: boolean, comment: string) =>
    api<{ status: DefectStatus }>(`/api/v1/defects/${id}/owner-request/decision`, post({ approve, comment })),
  link: (id: string, type: string, target: string) => api<DefectLink[]>(`/api/v1/defects/${id}/links`, post({ type, target })),
  exportUrl: (p: string, format: 'csv' | 'xlsx', f: Filter = {}) => {
    const q = query(f);
    return `/api/v1/projects/${p}/defects/export?format=${format}${q ? `&${q}` : ''}`;
  },
};

export const STATUS_TEXT: Record<DefectStatus, string> = {
  NEW: 'New', ASSIGNED: 'Assigned', IN_PROGRESS: 'In progress', FIXED: 'Fixed', RETEST: 'Ready for retest', CLOSED: 'Closed',
  REOPENED: 'Reopened', REJECTED: 'Rejected', DEFERRED: 'Deferred', ACCEPTED_RISK: 'Risk accepted',
};
