import { api } from './client';

/** A background job (FR-ORC-016). Only its requester may retry or resume it. */
export interface Job {
  id: string;
  type: string;
  status: string;
  projectId: string | null;
  requestedBy: string | null;
  attempt: number;
  maxAttempts: number;
  statusReason: string | null;
  errorCode: string | null;
}

export const jobsApi = {
  get: (jobId: string) => api<Job>(`/api/v1/jobs/${jobId}`),
  /** A failed or cancelled job runs again as a new attempt; logs and evidence of the failed one are kept (ERR-13). */
  retry: (jobId: string) =>
    api<Job>(`/api/v1/jobs/${jobId}/retry`, { method: 'POST', body: '{}', headers: { 'Idempotency-Key': crypto.randomUUID() } }),
  /** A paused job (for example after an AI provider outage, NFR-REL-02) continues where it stopped. */
  resume: (jobId: string) => api<Job>(`/api/v1/jobs/${jobId}/resume`, { method: 'POST', body: '{}' }),
};
