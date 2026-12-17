import { api } from './client';

export interface SourceRef {
  documentId?: string;
  version?: number;
  location?: string;
  questionKey?: string;
  changeRequest?: string;
}

export interface Requirement {
  id: string;
  key: string;
  type: string;
  status: string;
  version: number;
  text: string;
  priority: string;
  acceptanceCriteria: string;
  sourceRefs: SourceRef[];
  rationale: string;
  changeNote: string;
  createdBy: string;
  agentSessionId: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface RequirementVersion {
  version: number;
  type: string;
  status: string;
  text: string;
  priority: string;
  acceptanceCriteria: string;
  sourceRefs: SourceRef[];
  changeNote: string;
  createdBy: string;
  agentSessionId: string | null;
  createdAt: string;
}

export interface Answer {
  answerText: string;
  selectedOptions: string[];
  asAssumption: boolean;
  finalAnswer: boolean;
  answeredBy: string;
  answeredAt: string;
}

export interface Question {
  id: string;
  key: string;
  round: string;
  category: string;
  lens: string | null;
  text: string;
  reason: string;
  impact: string;
  priority: 'MANDATORY' | 'OPTIONAL';
  suggestedAnswers: string[];
  relatedRequirementKeys: string[];
  status: string;
  parentKey: string | null;
  duplicateOfKey: string | null;
  answer: Answer | null;
}

export interface RegisterEntry {
  id: string;
  register: string;
  entryKey: string;
  text: string;
  attributesJson: string;
  source: string;
  createdAt: string;
}

export interface Baseline {
  id: string;
  baselineNo: number;
  status: string;
  contentHash: string;
  summary: string;
  approvalId: string | null;
  changeRequestId: string | null;
  createdAt: string;
  decidedAt: string | null;
  items: number;
}

export interface BaselineDetail {
  baseline: Baseline;
  requirements: { key: string; type: string; priority: string; status: string; text: string; acceptanceCriteria: string; version: number }[];
  registers: unknown;
}

export interface Change {
  action: 'ADD' | 'MODIFY' | 'WITHDRAW';
  reqKey?: string | null;
  type?: string | null;
  text?: string | null;
  priority?: string | null;
  acceptanceCriteria?: string | null;
}

export interface ChangeRequest {
  id: string;
  crKey: string;
  title: string;
  description: string;
  changesJson: string;
  status: string;
  approvalId: string | null;
  baselineFrom: number;
  baselineTo: number | null;
  createdAt: string;
  decidedAt: string | null;
}

export const REQUIREMENT_TYPES: Record<string, string> = {
  FUNCTIONAL: 'Functional',
  NON_FUNCTIONAL: 'Non-functional',
  CONSTRAINT: 'Constraint',
  INTERFACE: 'Interface',
  DATA: 'Data',
};
export const PRIORITIES = ['MUST', 'SHOULD', 'COULD', 'WONT'];
export const REGISTERS: Record<string, string> = {
  ASSUMPTION: 'Assumptions',
  CONSTRAINT: 'Constraints',
  RISK: 'Risks',
  OPEN_ISSUE: 'Open issues',
};

const json = (body: unknown) => JSON.stringify(body);

export const requirementsApi = {
  list: (projectId: string) => api<Requirement[]>(`/api/v1/projects/${projectId}/requirements`),
  create: (projectId: string, body: { type: string; text: string; priority: string; acceptanceCriteria: string; rationale: string }) =>
    api<Requirement>(`/api/v1/projects/${projectId}/requirements`, { method: 'POST', body: json({ ...body, sourceRefs: [] }) }),
  edit: (id: string, body: { expectedVersion: number; text?: string; priority?: string; acceptanceCriteria?: string; status?: string;
    type?: string; changeNote: string }) =>
    api<Requirement>(`/api/v1/requirements/${id}`, { method: 'PATCH', body: json(body) }),
  versions: (id: string) => api<RequirementVersion[]>(`/api/v1/requirements/${id}/versions`),
  analyse: (projectId: string, mode: 'EXTRACT' | 'FOLLOW_UP', instructions: string) =>
    api<{ sessionId: string; jobId: string }>(`/api/v1/projects/${projectId}/analysis`, {
      method: 'POST',
      body: json({ mode, instructions: instructions || null }),
      headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  questionnaire: (projectId: string) => api<Question[]>(`/api/v1/projects/${projectId}/questionnaire`),
  answer: (questionId: string, body: { answerText: string; selectedOptions: string[]; asAssumption: boolean; finalAnswer: boolean }) =>
    api<Question>(`/api/v1/questions/${questionId}/answer`, { method: 'PUT', body: json(body) }),
  registers: (projectId: string) => api<RegisterEntry[]>(`/api/v1/projects/${projectId}/registers`),
  addRegister: (projectId: string, register: string, text: string) =>
    api<RegisterEntry>(`/api/v1/projects/${projectId}/registers`, { method: 'POST', body: json({ register, text }) }),
  draftBaseline: (projectId: string, summary: string) =>
    api<Baseline>(`/api/v1/projects/${projectId}/baseline-draft`, { method: 'POST', body: json({ summary }) }),
  baselines: (projectId: string) => api<Baseline[]>(`/api/v1/projects/${projectId}/baselines`),
  baseline: (id: string) => api<BaselineDetail>(`/api/v1/baselines/${id}`),
  exportUrl: (id: string, format: 'csv' | 'xlsx' | 'md') => `/api/v1/baselines/${id}/export?format=${format}`,
  changeRequests: (projectId: string) => api<ChangeRequest[]>(`/api/v1/projects/${projectId}/change-requests`),
  createChangeRequest: (projectId: string, title: string, description: string, changes: Change[]) =>
    api<ChangeRequest>(`/api/v1/projects/${projectId}/change-requests`, { method: 'POST', body: json({ title, description, changes }) }),
};

export function sourceLabel(ref: SourceRef): string {
  if (ref.questionKey) return `Answer to ${ref.questionKey}`;
  if (ref.changeRequest) return `Change request ${ref.changeRequest}`;
  return `Document v${ref.version ?? '?'}${ref.location ? `, ${ref.location}` : ''}`;
}
