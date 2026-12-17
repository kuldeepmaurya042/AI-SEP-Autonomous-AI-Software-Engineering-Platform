import { api } from './client';

export type SessionStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED' | 'CANCELLED_PERMISSION' | 'PAUSED_BUDGET'
  | 'BLOCKED_OPT_IN' | 'PAUSED_PROVIDER' | 'STEP_LIMIT';

export interface AgentSession {
  id: string;
  projectId: string;
  role: string;
  definitionVersion: number;
  modelId: string | null;
  requestedBy: string;
  jobId: string | null;
  goal: string;
  status: SessionStatus;
  stepCount: number;
  contentScopes: string[];
  detail: string | null;
  createdAt: string;
  updatedAt: string;
  finishedAt: string | null;
}

export type Block =
  | { type: 'text'; text: string }
  | { type: 'tool_call'; id: string; name: string; input: unknown }
  | { type: 'tool_result'; toolCallId: string; content: string; error: boolean };

export interface AgentMessage {
  seq: number;
  role: 'USER' | 'ASSISTANT';
  content: Block[];
  createdAt: string;
}

export interface ToolCall {
  toolCallId: string;
  toolKey: string;
  input: unknown;
  decision: 'ALLOWED' | 'DENIED';
  denyReason: string | null;
  result: string | null;
  error: boolean;
  childJobId: string | null;
  createdAt: string;
  finishedAt: string | null;
}

export interface LiveEvent {
  id: number;
  jobId: string;
  projectId: string | null;
  type: string;
  payload: Record<string, unknown>;
  createdAt: string;
}

/** Agent roles with the operation that starting a session needs (BR-06). */
export const AGENT_RUN_OPERATIONS: Record<string, string> = {
  ORCHESTRATOR: 'PLAN_CREATE',
  REQUIREMENTS_ANALYST: 'ANALYST_RUN',
  ARCHITECT: 'ARCHITECTURE_RUN',
  DEVELOPER: 'DEVELOPER_RUN',
  TESTER: 'TESTER_RUN',
  SECURITY_TESTER: 'SECURITY_TESTER_RUN',
  DOCUMENTATION: 'DOCUMENTATION_RUN',
};

export const agentsApi = {
  sessions: (projectId: string) => api<AgentSession[]>(`/api/v1/projects/${projectId}/agent-sessions`),
  session: (id: string) => api<AgentSession>(`/api/v1/agent-sessions/${id}`),
  messages: (id: string) => api<AgentMessage[]>(`/api/v1/agent-sessions/${id}/messages`),
  toolCalls: (id: string) => api<ToolCall[]>(`/api/v1/agent-sessions/${id}/tool-calls`),
  start: (projectId: string, role: string, goal: string) =>
    api<{ sessionId: string; jobId: string }>(`/api/v1/projects/${projectId}/agents/${role}/sessions`, {
      method: 'POST',
      body: JSON.stringify({ goal }),
      headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  cancel: (id: string) => api<AgentSession>(`/api/v1/agent-sessions/${id}/cancel`, { method: 'POST', body: '{}' }),
};
