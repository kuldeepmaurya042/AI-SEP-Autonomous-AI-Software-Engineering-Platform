import { api } from './client';

export type ExecStatus = 'PASS' | 'FAIL' | 'BLOCKED' | 'NOT_RUN';
export type ExecLabel = 'AUTOMATED' | 'AI-HEURISTIC' | 'HUMAN-EXECUTED';

export interface TestCase {
  id: string;
  key: string;
  planId: string;
  status: 'ACTIVE' | 'RETIRED';
  version: number;
  title: string;
  requirementKeys: string[];
  category: string;
  objective: string;
  preconditions: string;
  environment: string;
  testData: string;
  steps: string[];
  expected: string;
  executionMode: 'AUTOMATED' | 'MANUAL' | 'AI_HEURISTIC';
  automationRef: string | null;
  tags: string[];
  nfrTarget: { requirementKey: string; metric: string; operator: string; value: number } | null;
  changeNote: string;
  agentSessionId: string | null;
  updatedAt: string;
  latest: { status: ExecStatus; label: ExecLabel; environment: string; executedAt: string } | null;
}

export interface TestExecution {
  id: string;
  caseVersionId: string;
  status: ExecStatus;
  label: ExecLabel;
  environment: string;
  executorType: 'AGENT_JOB' | 'HUMAN';
  executedBy: string | null;
  actual: string;
  evidence: { runId: string; name: string; sha256?: string }[];
  measurements: Record<string, unknown> | null;
  nfrResult: 'TARGET_MET' | 'TARGET_MISSED' | 'MEASURED_NO_TARGET' | null;
  commitSha: string | null;
  purpose: string;
  sandboxRunId: string | null;
  testRunId: string | null;
  executedAt: string;
  /** The earlier person's result this one corrects (DATA-10); the earlier record is kept unchanged. */
  corrects: string | null;
}

export interface CaseDetail {
  case: TestCase;
  versions: (Omit<TestCase, 'id' | 'key' | 'planId' | 'status' | 'latest' | 'updatedAt'> & { createdAt: string })[];
  executions: TestExecution[];
}

export interface TestPlan { id: string; planKey: string; title: string; objective: string; baselineNo: number; createdAt: string }
export interface TestSuite { id: string; key: string; name: string; tags: string[]; runner: string; environmentAsset: string | null }
export interface SuiteRun {
  id: string;
  runner: string;
  status: 'RUNNING' | 'INGESTED';
  purpose: string;
  selectedCases: { key: string }[];
  summary: { PASS?: number; FAIL?: number; BLOCKED?: number; NOT_RUN?: number; notes?: string[]; runOutcome?: string } | null;
  sandboxRunId: string;
  createdAt: string;
}
export interface TestAsset { path: string; version: number; sizeBytes: number; changeNote: string; createdAt: string }
export interface CoverageRow {
  key: string;
  type: string;
  text: string;
  status: 'NO_CASES' | 'NOT_RUN' | 'PASS' | 'FAIL' | 'BLOCKED' | 'PARTIAL';
  cases: { key: string; title: string; latestStatus: string | null; latestLabel: string | null }[];
}
export interface Coverage { baselineNo: number | null; requirements: number; covered: number; passing: number; rows: CoverageRow[] }
export interface TestReport {
  basis: string;
  functional: Record<ExecStatus, number>;
  nonFunctional: Record<ExecStatus, number>;
  byLabel: Record<ExecLabel, number>;
  casesNotExecuted: number;
  failingOrBlocked: { case: string; title: string; status: string; environment: string; label: string; actual: string }[];
  performance: { case: string; title: string; result: string; target: unknown; measurements: Record<string, number> | null }[];
  aiHeuristic: { case: string; verdict: string; observations: string }[];
}

export const testingApi = {
  plans: (p: string) => api<TestPlan[]>(`/api/v1/projects/${p}/test-plans`),
  cases: (p: string) => api<TestCase[]>(`/api/v1/projects/${p}/test-cases`),
  testCase: (id: string) => api<CaseDetail>(`/api/v1/test-cases/${id}`),
  recordResult: (id: string, body: { status: ExecStatus; actual: string; environment: string; commitSha?: string; corrects?: string | null }) =>
    api<TestExecution>(`/api/v1/test-cases/${id}/executions`, { method: 'POST', body: JSON.stringify(body) }),
  suites: (p: string) => api<TestSuite[]>(`/api/v1/projects/${p}/test-suites`),
  createSuite: (p: string, body: { name: string; tags: string[]; runner: string; environmentAsset?: string }) =>
    api<TestSuite>(`/api/v1/projects/${p}/test-suites`, { method: 'POST', body: JSON.stringify(body) }),
  runSuite: (p: string, key: string) =>
    api<{ testRunId: string; cases: string[] }>(`/api/v1/projects/${p}/test-suites/${key}/runs`, {
      method: 'POST', headers: { 'Idempotency-Key': crypto.randomUUID() },
    }),
  runs: (p: string) => api<SuiteRun[]>(`/api/v1/projects/${p}/test-suite-runs`),
  coverage: (p: string) => api<Coverage>(`/api/v1/projects/${p}/coverage`),
  report: (p: string) => api<TestReport>(`/api/v1/projects/${p}/test-report`),
  assets: (p: string) => api<TestAsset[]>(`/api/v1/projects/${p}/test-assets`),
  asset: (p: string, path: string) =>
    api<{ path: string; content: string; version: number }>(`/api/v1/projects/${p}/test-assets/content?path=${encodeURIComponent(path)}`),
  /** expectedVersion is the version the editor opened (0 for a new file); a newer one gives 409 STALE_VERSION. */
  writeAsset: (p: string, path: string, content: string, expectedVersion: number) =>
    api<{ version: number }>(`/api/v1/projects/${p}/test-assets/content?path=${encodeURIComponent(path)}`, {
      method: 'PUT', body: JSON.stringify({ content, expectedVersion }),
    }),
};

export const LABEL_TEXT: Record<ExecLabel, string> = {
  AUTOMATED: 'Automated',
  'HUMAN-EXECUTED': 'Human-executed',
  'AI-HEURISTIC': 'AI heuristic',
};
