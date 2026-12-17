import { api } from './client';
import type { Stage } from './projects';

export type TaskStatus = 'PENDING' | 'RUNNING' | 'DONE' | 'FAILED' | 'CANCELLED' | 'SUPERSEDED';
export type TaskKind = 'WORK' | 'PLANNING' | 'REWORK' | 'FIX' | 'ASSESSMENT';

export interface PlanTask {
  key: string;
  kind: TaskKind;
  title: string;
  description: string;
  stage: Stage;
  capability: string;
  status: TaskStatus;
  requirementKeys: string[];
  dependsOn: string[];
  sessionId: string | null;
  jobId: string | null;
  attempts: number;
  result: string | null;
  cycle: number;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
}

export interface PlanInfo {
  version: number;
  goal: string;
  summary: string;
  proposedBy: string;
  agentSessionId: string | null;
  createdAt: string;
}

export interface PlanView {
  plan: PlanInfo | null;
  tasks: PlanTask[];
}

export type Availability = 'AVAILABLE' | 'UNAVAILABLE_CAPABILITY' | 'BLOCKED_INPUT' | 'BLOCKED_OPT_IN' | 'NOT_IN_SCOPE' | 'COMPLETE';

export interface PreflightReport {
  projectId: string;
  userId: string;
  stages: { stage: Stage; inScope: boolean; status: Availability; reason: string | null }[];
  canStart: boolean;
  blocker: string | null;
}

export type StageStatus = 'PENDING' | 'IN_PROGRESS' | 'COMPLETE' | 'NOT_PERFORMED' | 'BLOCKED';

export interface ExecutionView {
  state: {
    status: 'RUNNING' | 'PAUSED' | 'WAITING_APPROVAL' | 'COMPLETED';
    startedBy: string;
    startedAt: string;
    pauseReason: string | null;
    pendingApprovalId: string | null;
    pendingCheckpoint: string | null;
    fixCycles: number;
    updatedAt: string;
  } | null;
  stages: { stage: Stage; status: StageStatus; reason: string | null; updatedAt: string }[];
}

export interface ImplementationPlan {
  version: number;
  summary: string;
  items: { key: string; title: string; description?: string; requirementKeys: string[] }[];
  inputs: Record<string, unknown>;
  agentSessionId: string | null;
  createdAt: string;
}

export interface DeliverySummary {
  project: string;
  generatedAt: string;
  plan: string;
  stages: { stage: Stage; status: string; reason: string | null }[];
  performed: string[];
  notPerformed: string[];
  tasks: { task: string; kind: string; stage: string; title: string; status: string; agentSessionId: string | null }[];
  openDefects: { key: string; title: string; severity: string; status: string }[];
  openFindings: { key: string; title: string; severity: string; status: string; tool: string; confirmed: boolean }[];
  evidence: {
    architecturePackageHash: string | null;
    implementationPlanHash: string | null;
    repositoryHead: string | null;
    pullRequests: number;
  };
  releaseNote: string;
}

export interface ArchitectureArtifact {
  artifactType: string;
  version: number;
  title: string;
  content: string;
  basis: { statement: string; classification: string; requirementKeys?: string[] }[];
  inputs: Record<string, unknown>;
  changeNote: string;
  createdBy: string;
  agentSessionId: string | null;
  createdAt: string;
}

export interface ArchitectureDiagram {
  id: string;
  diagramKey: string;
  versionNo: number;
  artifactType: string | null;
  title: string;
  format: 'PLANTUML' | 'MERMAID';
  source: string;
  createdAt: string;
}

export interface Adr {
  key: string;
  version: number;
  title: string;
  status: string;
  context: string;
  decision: string;
  alternatives: string;
  consequences: string;
  supersedes: string | null;
  requirementKeys: string[];
  createdAt: string;
}

export interface ArchitectureChangeRequest {
  key: string;
  title: string;
  description: string;
  affected: string[];
  status: 'OPEN' | 'ACCEPTED' | 'REJECTED';
  resolution: string | null;
  createdAt: string;
  resolvedAt: string | null;
}

export interface Architecture {
  artifactTypes: string[];
  artifacts: ArchitectureArtifact[];
  diagrams: ArchitectureDiagram[];
  adrs: Adr[];
  changeRequests: ArchitectureChangeRequest[];
  packageHash: string | null;
}

/** 204 answers (nothing yet) arrive as null. */
async function optional<T>(path: string): Promise<T | null> {
  const value = await api<T | undefined>(path);
  return value ?? null;
}

export const orchestrationApi = {
  requestPlan: (projectId: string, goal: string) =>
    api<{ sessionId: string; jobId: string }>(`/api/v1/projects/${projectId}/plans`, {
      method: 'POST', body: JSON.stringify({ goal }), headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  plan: (projectId: string) => api<PlanView>(`/api/v1/projects/${projectId}/plan`),
  preflight: (projectId: string) => api<PreflightReport>(`/api/v1/projects/${projectId}/preflight`),
  confirm: (projectId: string) => api<PreflightReport>(`/api/v1/projects/${projectId}/preflight/confirm`, { method: 'POST' }),
  pause: (projectId: string) => api<ExecutionView>(`/api/v1/projects/${projectId}/execution/pause`, { method: 'POST' }),
  resume: (projectId: string) => api<ExecutionView>(`/api/v1/projects/${projectId}/execution/resume`, { method: 'POST' }),
  execution: (projectId: string) => api<ExecutionView>(`/api/v1/projects/${projectId}/execution`),
  implementationPlan: (projectId: string) => optional<ImplementationPlan>(`/api/v1/projects/${projectId}/implementation-plan`),
  deliverySummary: (projectId: string) => optional<DeliverySummary>(`/api/v1/projects/${projectId}/delivery-summary`),
  architecture: (projectId: string) => api<Architecture>(`/api/v1/projects/${projectId}/architecture`),
  artifactVersions: (projectId: string, type: string) =>
    api<ArchitectureArtifact[]>(`/api/v1/projects/${projectId}/architecture/artifacts/${type}/versions`),
};

export const AVAILABILITY_LABELS: Record<Availability, string> = {
  AVAILABLE: 'Available',
  UNAVAILABLE_CAPABILITY: 'Capability missing',
  BLOCKED_INPUT: 'Blocked: input missing',
  BLOCKED_OPT_IN: 'Blocked: cloud AI opt-in',
  NOT_IN_SCOPE: 'Not in scope',
  COMPLETE: 'Complete',
};

export const STAGE_STATUS_LABELS: Record<StageStatus, string> = {
  PENDING: 'Pending',
  IN_PROGRESS: 'In progress',
  COMPLETE: 'Complete',
  NOT_PERFORMED: 'Not performed',
  BLOCKED: 'Blocked',
};
