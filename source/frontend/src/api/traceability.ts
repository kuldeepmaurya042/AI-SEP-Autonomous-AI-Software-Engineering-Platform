import { api } from './client';

export interface TraceLink {
  id: string;
  fromType: string;
  fromId: string;
  toType: string;
  toId: string;
  linkType: string;
  origin: 'DERIVED' | 'MANUAL';
  label: string;
  createdBy: string | null;
}

export interface MatrixRow {
  requirement: string;
  type: string;
  text: string;
  design: string[];
  tasks: string[];
  commits: string[];
  testCases: string[];
  results: string[];
  defects: string[];
  findings: string[];
  documents: string[];
}

export interface Coverage {
  requirements: number;
  withDesign: number;
  withTasks: number;
  withCommits: number;
  withTests: number;
  passing: number;
  withDocuments: number;
  links: number;
}

export interface Matrix { rows: MatrixRow[]; coverage: Coverage; version: string }

export const NODE_TYPES = ['REQUIREMENT', 'BASELINE', 'ADR', 'ARCHITECTURE', 'TASK', 'JOB', 'COMMIT', 'TEST_CASE', 'EXECUTION',
  'RUN', 'DEFECT', 'FINDING', 'DOCUMENT_VERSION', 'RELEASE'];

export const traceApi = {
  matrix: (p: string) => api<Matrix>(`/api/v1/projects/${p}/rtm`),
  links: (p: string) => api<TraceLink[]>(`/api/v1/projects/${p}/trace-links`),
  add: (p: string, body: { fromType: string; fromId: string; toType: string; toId: string; linkType: string; label: string }) =>
    api<TraceLink>(`/api/v1/projects/${p}/trace-links`, { method: 'POST', body: JSON.stringify(body) }),
  remove: (id: string) => api<void>(`/api/v1/trace-links/${id}`, { method: 'DELETE' }),
  exportUrl: (p: string, format: 'csv' | 'xlsx') => `/api/v1/projects/${p}/rtm?format=${format}`,
};
