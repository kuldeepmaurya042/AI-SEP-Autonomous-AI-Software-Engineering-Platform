import { api } from './client';

export interface Evidence {
  runId: string;
  kind: 'LOG' | 'REPORT' | 'RESULT';
  name: string;
  storagePath: string;
  sha256: string;
  sizeBytes: number;
  createdAt: string;
}

export interface Run {
  id: string;
  projectId: string;
  jobId: string | null;
  kind: 'BUILD' | 'TEST' | 'SANDBOX';
  commands: string[];
  sourceAccess: string;
  network: string;
  status: 'PENDING' | 'RUNNING' | 'FINISHED';
  outcome: 'EXITED' | 'TIMED_OUT' | 'LIMIT_EXCEEDED' | 'CANCELLED' | 'INFRASTRUCTURE_ERROR' | null;
  exitCode: number | null;
  startedAt: string | null;
  finishedAt: string | null;
  durationMs: number | null;
  peakMemoryBytes: number | null;
  detail: string | null;
  createdAt: string;
  evidence: Evidence[];
}

export interface SandboxImage {
  id: string;
  name: string;
  reference: string;
  digest: string;
  purpose: string;
  description: string;
  active: boolean;
  registeredAt: string;
}

export interface ExecutionStatus {
  available: boolean;
  registeredImages: number;
  egressProxyRegistered: boolean;
  allowlist: string[];
}

const post = (body: unknown = {}): RequestInit => ({ method: 'POST', body: JSON.stringify(body) });

export const executionApi = {
  runs: (projectId: string) => api<Run[]>(`/api/v1/projects/${projectId}/runs`),
  run: (runId: string) => api<Run>(`/api/v1/runs/${runId}`),
  log: async (runId: string) => {
    const response = await fetch(`/api/v1/runs/${runId}/log`, { credentials: 'same-origin' });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    return response.text();
  },
  startBuild: (projectId: string) =>
    api<{ runId: string; jobId: string }>(`/api/v1/projects/${projectId}/builds`, {
      ...post(),
      headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  startTests: (projectId: string) =>
    api<{ runId: string; jobId: string }>(`/api/v1/projects/${projectId}/test-runs`, {
      ...post(),
      headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  status: () => api<ExecutionStatus>('/api/v1/admin/execution/status'),
  images: () => api<SandboxImage[]>('/api/v1/admin/sandbox-images'),
  register: (body: { name: string; reference: string; purpose: string; description: string }) =>
    api<SandboxImage>('/api/v1/admin/sandbox-images', post(body)),
  setActive: (id: string, active: boolean) =>
    api<SandboxImage>(`/api/v1/admin/sandbox-images/${id}/${active ? 'activate' : 'deactivate'}`, post()),
  setAllowlist: (hosts: string[]) =>
    api<string[]>('/api/v1/admin/execution/egress-allowlist', { method: 'PUT', body: JSON.stringify({ hosts }) }),
};
