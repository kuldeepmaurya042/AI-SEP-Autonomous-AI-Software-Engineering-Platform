import { api } from './client';

export interface Evidence { type: string; id: string; label: string }

export interface Criterion { id: string; title: string; met: boolean; detail: string; evidence: Evidence[] }

export interface Release {
  id: string;
  key: string;
  label: string;
  commitSha: string;
  status: 'PREPARING' | 'CANDIDATE' | 'RELEASED' | 'SUPERSEDED' | 'FAILED';
  manifestSha256: string | null;
  packageSha256: string | null;
  packageSize: number | null;
  detail: string;
  approvalId: string | null;
  jobId: string | null;
  createdAt: string;
  releasedAt: string | null;
  supersededAt: string | null;
}

export interface Readiness {
  projectState: string;
  commitSha: string | null;
  ready: boolean;
  preparable: boolean;
  criteria: Criterion[];
  requiredDocuments: string[];
  openRelease: Release | null;
}

export interface StageView { status: string; met: boolean; reasons: string[]; metSince: string | null; evaluatedAt: string }

export interface Deviation {
  id: string;
  requirementKey: string;
  reason: string;
  recordedBy: string;
  createdAt: string;
  withdrawnBy: string | null;
  withdrawnAt: string | null;
}

export interface Verification {
  id: string;
  runId: string;
  commitSha: string;
  guideVersionId: string;
  environment: string | null;
  commands: string[];
  createdAt: string;
}

export interface ReleaseDetail {
  release: Release;
  manifest: unknown;
  artifacts: { kind: string; name: string; sha256: string; sizeBytes: number }[];
}

export const STAGE_LABELS: Record<string, string> = {
  DEVELOPMENT_COMPLETE: 'Development complete',
  TESTING_COMPLETE: 'Testing complete',
  SECURITY_REVIEW_COMPLETE: 'Security review complete',
  DOCUMENTATION_COMPLETE: 'Documentation complete',
};

export const releaseApi = {
  readiness: (p: string) => api<Readiness>(`/api/v1/projects/${p}/release-readiness`),
  stages: (p: string) => api<{ projectState: string; stages: StageView[] }>(`/api/v1/projects/${p}/stage-status`),
  releases: (p: string) => api<Release[]>(`/api/v1/projects/${p}/releases`),
  detail: (id: string) => api<ReleaseDetail>(`/api/v1/releases/${id}`),
  prepare: (p: string, label: string) =>
    api<Release>(`/api/v1/projects/${p}/releases`, { method: 'POST', body: JSON.stringify({ label: label || null }) }),
  packageUrl: (id: string) => `/api/v1/releases/${id}/package`,
  verifications: (p: string) => api<Verification[]>(`/api/v1/projects/${p}/deployment-verifications`),
  verify: (p: string) => api<Verification>(`/api/v1/projects/${p}/deployment-verifications`, { method: 'POST' }),
  deviations: (p: string) => api<Deviation[]>(`/api/v1/projects/${p}/release-deviations`),
  recordDeviation: (p: string, requirementKey: string, reason: string) =>
    api<Deviation>(`/api/v1/projects/${p}/release-deviations`, { method: 'POST', body: JSON.stringify({ requirementKey, reason }) }),
  withdrawDeviation: (id: string) => api<{ status: string }>(`/api/v1/release-deviations/${id}/withdraw`, { method: 'POST' }),
};
