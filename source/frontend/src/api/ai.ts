import { api } from './client';

export interface AiStatus {
  provider: string;
  configured: boolean;
  endpointHost: string;
  capabilities: { streaming: boolean; strictTools: boolean; promptCaching: boolean };
  requestsPerMinute: number;
  outputTokensPerMinute: number;
  maxRetries: number;
}

export interface AiModel {
  modelId: string;
  displayName: string;
  contextWindow: number | null;
  maxOutputTokens: number | null;
  active: boolean;
  validatedAt: string | null;
  validationDetail: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ModelCheck {
  valid: boolean;
  modelId: string;
  displayName: string;
  contextWindow: number | null;
  maxOutputTokens: number | null;
  detail: string;
}

export interface ModelPrice {
  id: string;
  modelId: string;
  currency: string;
  inputPerMtok: number;
  outputPerMtok: number;
  cacheWritePerMtok: number;
  cacheReadPerMtok: number;
  effectiveFrom: string;
  createdAt: string;
}

export interface AgentDefinitionSummary {
  role: string;
  displayName: string;
  activeVersion: number;
  modelId: string | null;
  updatedAt: string;
}

export interface AgentVersion {
  versionNo: number;
  systemPrompt: string;
  allowedTools: string[];
  modelId: string | null;
  maxSteps: number;
  maxOutputTokens: number;
  turnTimeoutSeconds: number;
  notes: string;
  createdAt: string;
  active: boolean;
}

export interface NewAgentVersion {
  systemPrompt: string;
  allowedTools: string[];
  modelId: string | null;
  maxSteps: number;
  maxOutputTokens: number;
  turnTimeoutSeconds: number;
  notes: string;
  activate: boolean;
}

export interface Budget {
  scope: 'USER' | 'PROJECT';
  subjectId: string;
  subjectName: string;
  monthlyLimit: number;
  warnPercent: number;
  spent: number;
  reserved: number;
  period: string;
}

export interface UsageTotal {
  key: string;
  label: string;
  calls: number;
  inputTokens: number;
  outputTokens: number;
  cacheWriteTokens: number;
  cacheReadTokens: number;
  cost: number;
}

export const AGENT_LABELS: Record<string, string> = {
  ORCHESTRATOR: 'Orchestrator',
  REQUIREMENTS_ANALYST: 'Requirements Analyst',
  ARCHITECT: 'Architect',
  DEVELOPER: 'Developer',
  TESTER: 'Tester',
  SECURITY_TESTER: 'Security Tester',
  DOCUMENTATION: 'Documentation',
};

const post = (body: unknown = {}, method = 'POST'): RequestInit => ({ method, body: JSON.stringify(body) });
const base = '/api/v1/admin/ai';

export const aiApi = {
  status: () => api<AiStatus>(`${base}/status`),
  models: () => api<AiModel[]>(`${base}/models`),
  checkModel: (modelId: string) => api<ModelCheck>(`${base}/models/check`, post({ modelId })),
  approveModel: (body: { modelId: string; displayName?: string; contextWindow?: number | null; maxOutputTokens?: number | null; validate: boolean }) =>
    api<AiModel>(`${base}/models`, post(body)),
  updateModel: (modelId: string, body: { displayName?: string; contextWindow: number | null; maxOutputTokens: number | null; active: boolean }) =>
    api<AiModel>(`${base}/models/${encodeURIComponent(modelId)}`, post(body, 'PUT')),
  revalidate: (modelId: string) => api<AiModel>(`${base}/models/${encodeURIComponent(modelId)}/validate`, post()),
  prices: () => api<ModelPrice[]>(`${base}/prices`),
  addPrice: (body: { modelId: string; currency: string; inputPerMtok: number; outputPerMtok: number; cacheWritePerMtok: number; cacheReadPerMtok: number; effectiveFrom?: string | null }) =>
    api<ModelPrice>(`${base}/prices`, post(body)),
  agents: () => api<AgentDefinitionSummary[]>(`${base}/agents`),
  versions: (role: string) => api<AgentVersion[]>(`${base}/agents/${role}/versions`),
  createVersion: (role: string, body: NewAgentVersion) => api<{ role: string; versionNo: number }>(`${base}/agents/${role}/versions`, post(body)),
  activate: (role: string, version: number) => api<unknown>(`${base}/agents/${role}/activate`, post({ version })),
  rollback: (role: string) => api<unknown>(`${base}/agents/${role}/rollback`, post()),
  budgets: () => api<Budget[]>(`${base}/budgets`),
  setBudget: (scope: string, subjectId: string, monthlyLimit: number, warnPercent: number) =>
    api<Budget>(`${base}/budgets/${scope}/${subjectId}`, post({ monthlyLimit, warnPercent }, 'PUT')),
  removeBudget: (scope: string, subjectId: string) => api<void>(`${base}/budgets/${scope}/${subjectId}`, { method: 'DELETE' }),
  usage: (groupBy: string, from: string, to: string) =>
    api<UsageTotal[]>(`${base}/usage?${new URLSearchParams({ groupBy, ...(from ? { from } : {}), ...(to ? { to } : {}) })}`),
  exportUrl: (from: string, to: string) =>
    `${base}/usage/export?${new URLSearchParams({ ...(from ? { from } : {}), ...(to ? { to } : {}) })}`,
};
