import { api } from './client';

export type SessionState = 'PASSWORD_CHANGE_REQUIRED' | 'MFA_ENROLMENT_REQUIRED' | 'MFA_PENDING' | 'FULL';

export interface SessionUser {
  id: string;
  username: string;
  displayName: string;
  role: 'ADMIN' | 'USER';
  mfaEnabled: boolean;
}

export interface SessionView {
  state: SessionState;
  user: SessionUser;
}

const post = <T>(path: string, body: unknown = {}) =>
  api<T>(path, { method: 'POST', body: JSON.stringify(body) });

export const authApi = {
  me: () => api<SessionView>('/api/v1/auth/me'),
  login: (username: string, password: string) => post<SessionView>('/api/v1/auth/login', { username, password }),
  logout: () => post<void>('/api/v1/auth/logout'),
  verifyMfa: (code: string) => post<SessionView>('/api/v1/auth/mfa/verify', { code }),
  startEnrolment: () => post<{ secret: string; otpauthUri: string }>('/api/v1/auth/mfa/enrol/start'),
  confirmEnrolment: (code: string) =>
    post<{ state: SessionState; recoveryCodes: string[] }>('/api/v1/auth/mfa/enrol/confirm', { code }),
  changePassword: (currentPassword: string, newPassword: string) =>
    post<SessionView>('/api/v1/auth/password/change', { currentPassword, newPassword }),
  resetAvailable: () => api<{ available: boolean }>('/api/v1/auth/password/reset-available'),
  requestReset: (email: string) => post<{ message: string }>('/api/v1/auth/password/reset-request', { email }),
  reset: (token: string, newPassword: string) => post<void>('/api/v1/auth/password/reset', { token, newPassword }),
  setupStatus: () => api<{ setupRequired: boolean }>('/api/v1/setup/status'),
  setup: (body: { token: string; username: string; email: string; displayName: string; password: string }) =>
    post<{ username: string; next: string }>('/api/v1/setup', body),
};

/** Route each session state must be on before the rest of the app is reachable. */
export function routeForState(state: SessionState): string {
  switch (state) {
    case 'PASSWORD_CHANGE_REQUIRED':
      return '/password/change';
    case 'MFA_ENROLMENT_REQUIRED':
      return '/mfa/enrol';
    case 'MFA_PENDING':
      return '/mfa/verify';
    case 'FULL':
      return '/';
  }
}
