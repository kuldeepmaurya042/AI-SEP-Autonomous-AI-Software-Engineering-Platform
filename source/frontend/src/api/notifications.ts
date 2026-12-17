import { api } from './client';

export interface Notification {
  id: string;
  type: string;
  typeLabel: string;
  projectId: string | null;
  title: string;
  body: string;
  link: string;
  createdAt: string;
  readAt: string | null;
  emailStatus: 'NOT_REQUESTED' | 'PENDING' | 'SENT' | 'FAILED';
}

export interface NotificationPage { items: Notification[]; unreadCount: number }

export interface NotificationPreferences {
  emailEnabled: boolean;
  types: string[];
  version: number;
  emailAvailable: boolean;
  availableTypes: { key: string; label: string }[];
}

export const notificationsApi = {
  list: (unreadOnly = false, limit = 30) =>
    api<NotificationPage>(`/api/v1/notifications?unreadOnly=${unreadOnly}&limit=${limit}`),
  unread: () => api<{ unreadCount: number }>('/api/v1/notifications/unread-count'),
  read: (id: string) => api<{ unreadCount: number }>(`/api/v1/notifications/${id}/read`, { method: 'POST' }),
  readAll: () => api<{ unreadCount: number }>('/api/v1/notifications/read-all', { method: 'POST' }),
  preferences: () => api<NotificationPreferences>('/api/v1/notifications/preferences'),
  savePreferences: (p: { emailEnabled: boolean; types: string[]; version: number }) =>
    api<NotificationPreferences>('/api/v1/notifications/preferences', { method: 'PUT', body: JSON.stringify(p) }),
};
