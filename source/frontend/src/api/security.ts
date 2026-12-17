import { api } from './client';

export const SCAN_TOOLS = ['ZAP_BASELINE', 'ZAP_ACTIVE', 'TRIVY_FS', 'TRIVY_CONFIG', 'TRIVY_SECRET', 'TRIVY_IMAGE',
  'DEPENDENCY_CHECK', 'SONARQUBE'] as const;
export type ScanTool = (typeof SCAN_TOOLS)[number];
export const TARGET_TYPES = ['TEST_ENVIRONMENT', 'SOURCE', 'IMAGE', 'SONARQUBE_PROJECT'] as const;

export interface ScopeTarget { type: string; ref: string; label: string; authenticated: boolean; authHeaderName?: string }
export interface Scope {
  id: string; version: number; status: 'DRAFT' | 'CONFIRMED' | 'SUPERSEDED'; targets: ScopeTarget[]; tools: ScanTool[];
  windowStart: string; windowEnd: string; authorizationStatement: string; createdBy: string; agentSessionId: string | null;
  confirmedBy: string | null; confirmedAt: string | null; createdAt: string; active: boolean;
}
export interface ScopeInput {
  targets: { type: string; ref: string; authHeaderName?: string; authHeaderValue?: string }[];
  tools: string[]; windowStart: string; windowEnd: string; authorizationStatement: string;
}
export interface Scan {
  id: string; tool: ScanTool; targetLabel: string; sandboxRunId: string | null; purpose: string;
  status: 'RUNNING' | 'INGESTED' | 'NOT_RUN'; summary: Record<string, unknown> | null; requestedBy: string;
  agentSessionId: string | null; createdAt: string; ingestedAt: string | null;
}
export interface Finding {
  id: string; key: string; title: string; description: string; cwe: number | null; severity: string; status: string;
  tool: string; ruleId: string; location: Record<string, unknown>; confirmation: 'TOOL' | 'AI_REVIEW' | 'CONFIRMED';
  reviewCategory: string | null; evidence: Record<string, unknown>[]; assigneeId: string | null; fixCommit: string | null;
  fixedAt: string | null; createdAt: string; updatedAt: string;
}
export interface HistoryEntry {
  id: string; fromStatus: string | null; toStatus: string; actorId: string | null; actorKind: string; agentRole: string | null;
  comment: string; evidence: Record<string, unknown>; at: string;
}
export interface Available { to: string; needs: string; request: boolean }
export interface FindingDetail {
  finding: Finding; history: HistoryEntry[];
  requests: { id: string; targetStatus: string; justification: string; status: string }[]; available: Available[];
}
export interface ReportTool { tool: string; inScope: boolean; status: 'RAN' | 'NOT_RUN'; reason?: string; findings?: number; target?: string }
export interface SecurityReport { tools: ReportTool[]; blockingRelease: string[]; unconfirmedReviewFindings: unknown[] }
export interface SonarView { configured: boolean; baseUrl: string | null; tokenHint: string | null }

const post = (body: unknown) => ({ method: 'POST', body: JSON.stringify(body) });

export const securityApi = {
  scopes: (p: string) => api<Scope[]>(`/api/v1/projects/${p}/security/scopes`),
  propose: (p: string, body: ScopeInput) => api<Scope>(`/api/v1/projects/${p}/security/scopes`, post(body)),
  confirm: (scopeId: string) => api<Scope>(`/api/v1/security/scopes/${scopeId}/confirm`, post({})),
  scans: (p: string) => api<Scan[]>(`/api/v1/projects/${p}/security/scans`),
  scan: (p: string, tool: string, target?: string) => api<{ scanId: string; status: string; message: string }>(
    `/api/v1/projects/${p}/security/scans`,
    { method: 'POST', body: JSON.stringify({ tool, target: target || undefined }), headers: { 'Idempotency-Key': crypto.randomUUID() } }),
  findings: (p: string, q = '') => api<Finding[]>(`/api/v1/projects/${p}/security/findings${q ? `?${q}` : ''}`),
  finding: (id: string) => api<FindingDetail>(`/api/v1/security/findings/${id}`),
  transition: (id: string, body: Record<string, string | undefined>) =>
    api<{ status: string; pendingOwner: boolean }>(`/api/v1/security/findings/${id}/transitions`, post(body)),
  confirmFinding: (id: string, body: { toolFinding?: string; reproduction?: string }) =>
    api<Finding>(`/api/v1/security/findings/${id}/confirm`, post(body)),
  decide: (id: string, approve: boolean, comment: string) =>
    api<{ status: string }>(`/api/v1/security/findings/${id}/owner-request/decision`, post({ approve, comment })),
  raiseDefect: (id: string) => api<{ defectKey: string }>(`/api/v1/security/findings/${id}/defect`, post({})),
  report: (p: string) => api<SecurityReport>(`/api/v1/projects/${p}/security/report`),
  reportUrl: (p: string) => `/api/v1/projects/${p}/security/report?format=md`,
  sonar: () => api<SonarView>('/api/v1/admin/security/sonarqube'),
  saveSonar: (baseUrl: string, token: string) => api<SonarView>('/api/v1/admin/security/sonarqube',
    { method: 'PUT', body: JSON.stringify({ baseUrl, token: token || undefined }) }),
};
