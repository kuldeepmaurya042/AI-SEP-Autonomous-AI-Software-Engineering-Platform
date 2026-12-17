import { api, apiWithHeaders } from './client';

export type Role = 'ADMIN' | 'USER';
export type UserStatus = 'ACTIVE' | 'DISABLED';
export type CapabilityKey = 'ARCHITECT' | 'DEVELOPER' | 'TESTER' | 'SECURITY_TESTER' | 'DOCUMENTATION';
export type MfaEnforcement = 'NONE' | 'ADMINS' | 'ALL';

export const CAPABILITIES: { key: CapabilityKey; label: string; flag: string }[] = [
  { key: 'ARCHITECT', label: 'Architect', flag: 'ARCHITECT_ACCESS' },
  { key: 'DEVELOPER', label: 'Developer', flag: 'DEVELOPER_ACCESS' },
  { key: 'TESTER', label: 'Tester', flag: 'TESTER_ACCESS' },
  { key: 'SECURITY_TESTER', label: 'Security Tester', flag: 'SECURITY_TESTER_ACCESS' },
  { key: 'DOCUMENTATION', label: 'Documentation', flag: 'DOCUMENTATION_ACCESS' },
];

export interface AdminUser {
  id: string;
  username: string;
  email: string;
  displayName: string;
  role: Role;
  status: UserStatus;
  mfaEnabled: boolean;
  mfaRequired: boolean;
  mustChangePassword: boolean;
  adminLocked: boolean;
  lockedUntil: string | null;
  lastLoginAt: string | null;
  createdAt: string;
  version: number;
  capabilities: CapabilityKey[];
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

export interface UserQuery {
  q?: string;
  role?: Role | '';
  status?: UserStatus | '';
  capability?: CapabilityKey | '';
  neverLoggedIn?: boolean;
  page: number;
  size: number;
  sort: string;
}

export interface ActivityItem {
  at: string;
  summary: string;
  projectId: string | null;
  reference: string | null;
}

export interface Activity {
  userId: string;
  sections: { key: string; label: string; items: ActivityItem[] }[];
}

export interface MyAccess {
  capabilities: { key: CapabilityKey; permissionFlag: string; label: string }[];
  operations: string[];
}

const json = (method: string, body?: unknown, headers: Record<string, string> = {}): RequestInit => ({
  method,
  headers,
  body: body === undefined ? undefined : JSON.stringify(body),
});

const base = '/api/v1/admin/users';

export const adminApi = {
  listUsers(query: UserQuery) {
    const params = new URLSearchParams();
    Object.entries(query).forEach(([k, v]) => {
      if (v !== undefined && v !== '' && v !== false) params.set(k, String(v));
    });
    return api<Page<AdminUser>>(`${base}?${params.toString()}`);
  },
  async getUser(id: string) {
    const { data, headers } = await apiWithHeaders<AdminUser>(`${base}/${id}`);
    return { user: data, etag: headers.get('ETag') ?? `"${data.version}"` };
  },
  createUser(body: {
    username: string;
    email: string;
    displayName: string;
    role: Role;
    capabilities: CapabilityKey[];
    credentialDelivery: 'TEMPORARY_PASSWORD' | 'EMAIL_LINK';
    mfaRequired: boolean;
  }) {
    return api<{ user: AdminUser; temporaryPassword: string | null }>(base, json('POST', body));
  },
  async updateUser(
    id: string,
    etag: string,
    body: Partial<Pick<AdminUser, 'email' | 'displayName' | 'role' | 'mfaRequired'>>,
  ) {
    const { data, headers } = await apiWithHeaders<AdminUser>(`${base}/${id}`, json('PATCH', body, { 'If-Match': etag }));
    return { user: data, etag: headers.get('ETag') ?? `"${data.version}"` };
  },
  action(id: string, action: 'activate' | 'deactivate' | 'lock' | 'unlock' | 'reset-mfa') {
    return api<AdminUser>(`${base}/${id}/${action}`, json('POST', {}));
  },
  resetPassword(id: string) {
    return api<{ temporaryPassword: string }>(`${base}/${id}/reset-password`, json('POST', {}));
  },
  grant(id: string, capability: CapabilityKey) {
    return api<{ changed: boolean }>(`${base}/${id}/capabilities/${capability}`, json('PUT', {}));
  },
  revoke(id: string, capability: CapabilityKey, reason: string) {
    return api<{ changed: boolean }>(`${base}/${id}/capabilities/${capability}`, json('DELETE', { reason }));
  },
  activity(id: string) {
    return api<Activity>(`${base}/${id}/activity`);
  },
  getMfaEnforcement() {
    return api<{ enforcement: MfaEnforcement }>('/api/v1/admin/security/mfa-enforcement');
  },
  setMfaEnforcement(enforcement: MfaEnforcement) {
    return api<{ enforcement: MfaEnforcement }>('/api/v1/admin/security/mfa-enforcement', json('PUT', { enforcement }));
  },
  myAccess() {
    return api<MyAccess>('/api/v1/me/access');
  },
};

export interface AuditRecord {
  seq: number;
  occurredAt: string;
  actorId: string | null;
  actorType: string;
  eventType: string;
  projectId: string | null;
  target: Record<string, unknown>;
  outcome: string;
  correlationId: string;
}

export interface AuditFilter { actorId?: string; projectId?: string; eventType?: string; from?: string; to?: string }

const auditQuery = (f: AuditFilter) =>
  Object.entries(f).filter(([, v]) => v).map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`).join('&');

export const auditApi = {
  search: (f: AuditFilter, page: number, size = 50) =>
    api<{ items: AuditRecord[]; page: number; size: number; total: number }>(`/api/v1/admin/audit?${auditQuery(f)}&page=${page}&size=${size}`),
  exportUrl: (f: AuditFilter) => `/api/v1/admin/audit/export?${auditQuery(f)}`,
  verify: () => api<{ intact: boolean; recordsChecked: number; firstBrokenSeq: number | null; archivedThroughSeq: number | null }>(
    '/api/v1/admin/audit/verify', { method: 'POST' }),
  retention: () => api<AuditRetention>('/api/v1/admin/audit/retention'),
};

export interface AuditArchive { firstSeq: number; lastSeq: number; records: number; oldestAt: string; newestAt: string; name: string; sha256: string; archivedAt: string }
export interface AuditRetention { retentionDays: number; pastRetention: number; oldestRecordAt: string | null; archives: AuditArchive[] }

export interface KeyStore { name: string; total: number; onOlderKey: number }
export interface KeyRotationStatus { currentKeyVersion: number; stores: KeyStore[]; onOlderKey: number }

export const keyRotationApi = {
  status: () => api<KeyRotationStatus>('/api/v1/admin/security/key-rotation'),
  reencrypt: () => api<KeyRotationStatus>('/api/v1/admin/security/key-rotation', { method: 'POST' }),
};

// Runtime settings and integrations (FR-CFG-002, FR-CFG-003) ------------------------------------

export type SettingType = 'INTEGER' | 'TEXT' | 'EMAIL' | 'SECRET' | 'BOOLEAN' | 'CHOICE';
export type SettingValue = string | number | boolean | null;

export interface SettingFieldView {
  name: string;
  label: string;
  type: SettingType;
  value: SettingValue;
  defaultValue: SettingValue;
  overridden: boolean;
  secretSet: boolean;
  min: number | null;
  max: number | null;
  unit: string | null;
  help: string;
  options: string[];
}

export interface SettingsSectionView {
  key: string;
  title: string;
  description: string;
  version: number;
  updatedAt: string | null;
  updatedBy: string | null;
  fields: SettingFieldView[];
}

export interface IntegrationCheck { status: 'OK' | 'FAILED' | 'NOT_CONFIGURED'; detail: string; elapsedMillis: number; checkedAt: string; checkedBy: string | null }
export interface IntegrationView { name: string; title: string; configured: boolean; lastCheck: IntegrationCheck | null }

export const settingsApi = {
  list: () => api<SettingsSectionView[]>('/api/v1/admin/settings'),
  update: (key: string, version: number, values: Record<string, SettingValue>) =>
    api<SettingsSectionView>(`/api/v1/admin/settings/${encodeURIComponent(key)}`, json('PUT', { version, values })),
  integrations: () => api<IntegrationView[]>('/api/v1/admin/integrations'),
  test: (name: string) => api<IntegrationView>(`/api/v1/admin/integrations/${encodeURIComponent(name)}/test`, { method: 'POST' }),
};

export interface About { product: string; version: string; legalOwner: string | null; licence: string | null; thirdPartyLicences: string | null }

export const aboutApi = { get: () => api<About>('/api/v1/system/about') };
