import { api } from './client';

export type GeneratedStatus = 'RENDERING' | 'INCOMPLETE' | 'COMPLETE' | 'REVIEW_REQUIRED' | 'PENDING_APPROVAL' | 'APPROVED'
  | 'REJECTED' | 'FAILED';

export interface DocumentTypeInfo {
  type: string;
  abbreviation: string;
  title: string;
  capabilities: string[];
  allowed: boolean;
  sections: { key: string; title: string; datasets: string[]; prose: boolean; appendix: boolean }[];
  formats: string[];
}

export interface GeneratedDocument {
  id: string;
  type: string;
  documentNumber: string;
  title: string;
  currentVersion: number;
  status: GeneratedStatus | null;
  missingEvidence: number;
  reviewReason: string | null;
  baselineNo: number | null;
  commitSha: string | null;
  jobId: string | null;
  updatedAt: string;
}

export interface VersionSummary {
  id: string;
  versionNo: number;
  status: GeneratedStatus;
  missingEvidence: number;
  reviewReason: string | null;
  ownerRole: string;
  changeNote: string;
  createdAt: string;
  completedAt: string | null;
}

export interface DocumentDetail {
  id: string;
  type: string;
  documentNumber: string;
  title: string;
  currentVersion: number;
  versions: VersionSummary[];
}

export interface FileView { id: string; format: string; fileName: string; contentType: string; sha256: string; sizeBytes: number }

export interface VersionView extends VersionSummary {
  documentId: string;
  baselineNo: number | null;
  commitSha: string | null;
  evidence: string[];
  adrs: string[];
  inputs: { datasets?: Record<string, string>; context?: Record<string, string> };
  renderDetail: string;
  formats: string[];
  jobId: string | null;
  approvalId: string | null;
  files: FileView[];
  gaps: { section: string; records: string; reason: string }[];
}

export interface Narrative { id: string; section: string; text: string; sources: string[]; agent: boolean; createdAt: string }

export interface Generation { documentId: string; versionId: string; versionNo: number; jobId: string }

export interface Template {
  id: string;
  documentType: string | null;
  format: 'DOCX' | 'MARKDOWN' | 'HTML' | 'TEXT';
  versionNo: number;
  sha256: string;
  sizeBytes: number;
  status: 'ACTIVE' | 'INACTIVE';
  note: string;
  createdAt: string;
}

const json = (method: string, body: unknown) => ({ method, body: JSON.stringify(body) });

export const generatedApi = {
  types: (p: string) => api<DocumentTypeInfo[]>(`/api/v1/projects/${p}/document-types`),
  list: (p: string) => api<GeneratedDocument[]>(`/api/v1/projects/${p}/generated-documents`),
  generate: (p: string, type: string, changeNote?: string) =>
    api<Generation>(`/api/v1/projects/${p}/generated-documents`, json('POST', { type, changeNote: changeNote ?? null })),
  detail: (id: string) => api<DocumentDetail>(`/api/v1/generated-documents/${id}`),
  version: (id: string, v: number) => api<VersionView>(`/api/v1/generated-documents/${id}/versions/${v}`),
  submit: (id: string, comment: string) => api<VersionSummary>(`/api/v1/generated-documents/${id}/submit`, json('POST', { comment })),
  narrative: (p: string, type: string) => api<Narrative[]>(`/api/v1/projects/${p}/document-narrative?type=${encodeURIComponent(type)}`),
  /** replacing is the id of the section's narrative the editor saw (null for none); a newer one gives 409 STALE_VERSION. */
  writeNarrative: (p: string, body: { type: string; section: string; text: string; sources: string[]; replacing: string | null }) =>
    api<Narrative>(`/api/v1/projects/${p}/document-narrative`, json('PUT', body)),
  fileUrl: (id: string, v: number, file: string) =>
    `/api/v1/generated-documents/${id}/versions/${v}/download?file=${encodeURIComponent(file)}`,
  zipUrl: (id: string, v: number) => `/api/v1/generated-documents/${id}/versions/${v}/download?format=ZIP`,
  templates: () => api<Template[]>('/api/v1/admin/document-templates'),
  uploadTemplate: (file: File, format: string, documentType: string, note: string) => {
    const form = new FormData();
    form.append('file', file);
    form.append('format', format);
    if (documentType) form.append('documentType', documentType);
    if (note) form.append('note', note);
    return api<Template>('/api/v1/admin/document-templates', { method: 'POST', body: form });
  },
  activateTemplate: (id: string) => api<Template>(`/api/v1/admin/document-templates/${id}/activate`, { method: 'POST' }),
  deactivateTemplate: (id: string) => api<Template>(`/api/v1/admin/document-templates/${id}/deactivate`, { method: 'POST' }),
  templateUrl: (id: string, what: 'download' | 'preview') => `/api/v1/admin/document-templates/${id}/${what}`,
};

export const STATUS_TEXT: Record<GeneratedStatus, string> = {
  RENDERING: 'Rendering',
  INCOMPLETE: 'Incomplete — evidence missing',
  COMPLETE: 'Complete',
  REVIEW_REQUIRED: 'Review required — inputs changed',
  PENDING_APPROVAL: 'Waiting for approval',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  FAILED: 'Failed to render',
};
