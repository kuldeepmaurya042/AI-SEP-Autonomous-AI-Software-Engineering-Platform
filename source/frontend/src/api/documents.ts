import { api } from './client';

export type ScanStatus = 'CLEAN' | 'INFECTED' | 'UNSCANNED' | 'NOT_APPLICABLE';
export type ParseStatus = 'PENDING' | 'RUNNING' | 'OK' | 'PARTIAL' | 'EMPTY' | 'ENCRYPTED' | 'CORRUPT' | 'FAILED' | 'NOT_PARSED';

export interface DocumentVersion {
  id: string;
  documentId: string;
  versionNo: number;
  originalFilename: string;
  extension: string;
  detectedType: string;
  sha256: string;
  sizeBytes: number;
  scanStatus: ScanStatus;
  scanDetail: string | null;
  parseStatus: ParseStatus;
  parseDetail: string | null;
  jobId: string | null;
  uploadedBy: string;
  createdAt: string;
}

export interface ProjectDocument {
  id: string;
  projectId: string;
  logicalName: string;
  currentVersion: number;
  createdAt: string;
  updatedAt: string;
  current: DocumentVersion | null;
}

export interface Fragment {
  seq: number;
  kind: 'TEXT' | 'TABLE' | 'OCR';
  content: string;
  ref: Record<string, unknown>;
  confidence: number | null;
  lowConfidence: boolean;
  partial: boolean;
}

export interface ScannerStatus {
  configured: boolean;
  unscannedAcknowledged: boolean;
}

export const documentsApi = {
  list: (projectId: string) => api<ProjectDocument[]>(`/api/v1/projects/${projectId}/documents`),
  versions: (documentId: string) => api<DocumentVersion[]>(`/api/v1/documents/${documentId}/versions`),
  fragments: (documentId: string, version: number) =>
    api<Fragment[]>(`/api/v1/documents/${documentId}/versions/${version}/fragments`),
  upload: (projectId: string, file: File, documentId?: string) => {
    const form = new FormData();
    form.append('file', file);
    if (documentId) form.append('documentId', documentId);
    return api<DocumentVersion>(`/api/v1/projects/${projectId}/documents`, { method: 'POST', body: form });
  },
  submitText: (projectId: string, title: string, markdown: string, documentId?: string) =>
    api<DocumentVersion>(`/api/v1/projects/${projectId}/documents/text`, {
      method: 'POST',
      body: JSON.stringify({ title, markdown, documentId: documentId ?? null }),
    }),
  originalUrl: (documentId: string, version: number) => `/api/v1/documents/${documentId}/versions/${version}/original`,
  scanner: () => api<ScannerStatus>('/api/v1/admin/intake/scanner'),
  setScanner: (unscannedAcknowledged: boolean) =>
    api<ScannerStatus>('/api/v1/admin/intake/scanner', { method: 'PUT', body: JSON.stringify({ unscannedAcknowledged }) }),
};
