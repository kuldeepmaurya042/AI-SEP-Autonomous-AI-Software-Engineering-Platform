import { api } from './client';

export type DashboardStatus = 'OK' | 'INFO' | 'WARNING' | 'ALERT';

export interface Indicator {
  key: string;
  title: string;
  status: DashboardStatus;
  headline: string;
  metrics: { label: string; value: string }[];
  link: string | null;
  order: number;
}

export interface PanelRow { label: string; detail: string; status: DashboardStatus; link: string | null }

export interface Panel { key: string; title: string; rows: PanelRow[]; total: number; empty: string; order: number }

export const dashboardApi = {
  admin: () => api<{ generatedAt: string; indicators: Indicator[] }>('/api/v1/dashboard/admin'),
  me: () => api<{ generatedAt: string; panels: Panel[] }>('/api/v1/dashboard/me'),
};

export const STATUS_LABEL: Record<DashboardStatus, string> = { OK: 'OK', INFO: 'Information', WARNING: 'Needs attention', ALERT: 'Alert' };
export const STATUS_COLOR: Record<DashboardStatus, 'success' | 'info' | 'warning' | 'error'> = {
  OK: 'success', INFO: 'info', WARNING: 'warning', ALERT: 'error',
};
