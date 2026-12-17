/**
 * The project workspace sections (FR-PRJ-012). Each is listed only when the user holds its read
 * operation in this project; the server checks the same operation on every request. Sections whose
 * module arrives in a later increment say so instead of showing an empty or simulated page.
 */
export interface Section {
  key: string;
  label: string;
  readOperation: string;
  /** Increment that delivers the section's content; absent when it is available now. */
  arrivesIn?: string;
}

export const SECTIONS: Section[] = [
  { key: 'overview', label: 'Overview', readOperation: 'PROJECT_READ' },
  { key: 'requirements', label: 'Requirements', readOperation: 'REQUIREMENT_READ' },
  { key: 'clarifications', label: 'Clarifications', readOperation: 'REQUIREMENT_READ' },
  { key: 'architecture', label: 'Architecture', readOperation: 'REQUIREMENT_READ' },
  { key: 'development', label: 'Development', readOperation: 'SOURCE_READ' },
  { key: 'testing', label: 'Testing', readOperation: 'TEST_READ' },
  { key: 'defects', label: 'Defects', readOperation: 'DEFECT_READ' },
  { key: 'security', label: 'Security', readOperation: 'SECURITY_READ' },
  { key: 'documents', label: 'Documents', readOperation: 'DOCUMENT_READ' },
  { key: 'generated', label: 'Generated documents', readOperation: 'GENERATED_DOCUMENT_READ' },
  { key: 'traceability', label: 'Traceability', readOperation: 'TRACEABILITY_READ' },
  { key: 'approvals', label: 'Approvals', readOperation: 'APPROVAL_READ' },
  { key: 'release', label: 'Release', readOperation: 'RELEASE_READ' },
  { key: 'activity', label: 'Activity', readOperation: 'AGENT_SESSION_READ' },
];

/** Project management pages next to the sections. */
export const MANAGEMENT: Section[] = [
  { key: 'members', label: 'Members', readOperation: 'MEMBER_READ' },
  { key: 'settings', label: 'Settings', readOperation: 'PROJECT_READ' },
  { key: 'cloud-ai', label: 'Cloud AI', readOperation: 'OPTIN_READ' },
];
