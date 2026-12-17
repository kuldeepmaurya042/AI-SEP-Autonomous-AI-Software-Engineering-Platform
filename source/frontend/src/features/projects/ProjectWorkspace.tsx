import { Alert, Box, Chip, List, ListItemButton, ListItemText, ListSubheader, Paper, Stack, Typography } from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { Link as RouterLink, Navigate, useParams } from 'react-router';
import { projectsApi, STATE_LABELS } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { ActivitySection } from './ActivitySection';
import { ApprovalsSection } from './ApprovalsSection';
import { ArchitectureSection } from './ArchitectureSection';
import { TestingSection } from './TestingSection';
import { ClarificationsSection } from './ClarificationsSection';
import { CloudAiSection } from './CloudAiSection';
import { DefectsSection } from './DefectsSection';
import { SecuritySection } from './SecuritySection';
import { GeneratedDocumentsSection } from './GeneratedDocumentsSection';
import { TraceabilitySection } from './TraceabilitySection';
import { DevelopmentSection } from './DevelopmentSection';
import { DocumentsSection } from './DocumentsSection';
import { MembersSection } from './MembersSection';
import { ReleaseSection } from './ReleaseSection';
import { RequirementsSection } from './RequirementsSection';
import { RunsPanel } from './RunsPanel';
import { OverviewSection } from './OverviewSection';
import { MANAGEMENT, SECTIONS } from './sections';
import { SettingsSection } from './SettingsSection';

const ROLE_LABELS: Record<string, string> = { OWNER: 'Owner', CONTRIBUTOR: 'Contributor', VIEWER: 'Viewer' };

/** The project workspace: header, permitted sections, and the selected section (FR-PRJ-012). */
export function ProjectWorkspace() {
  const { id = '', section = 'overview' } = useParams();
  const query = useQuery({ queryKey: ['project', id], queryFn: () => projectsApi.get(id) });

  if (query.isPending) return <Typography>Loading…</Typography>;
  if (query.error) return <Alert severity="error">{errorMessage(query.error)}</Alert>;
  const { project, etag } = query.data;
  const allowed = new Set(project.allowedOperations);
  const visible = SECTIONS.filter((s) => allowed.has(s.readOperation));
  const management = MANAGEMENT.filter((s) => allowed.has(s.readOperation));
  const current = [...visible, ...management].find((s) => s.key === section);
  if (!current) return <Navigate to={`/projects/${id}`} replace />;

  return (
    <Stack spacing={2}>
      <Box>
        <RouterLink to="/projects">← Projects</RouterLink>
        <Typography variant="h4" component="h1" sx={{ mt: 1 }}>
          {project.name} <Typography component="span" color="text.secondary">{project.key}</Typography>
        </Typography>
        <Stack direction="row" spacing={1} sx={{ mt: 1 }}>
          <Chip label={STATE_LABELS[project.state] ?? project.state} color={project.state === 'FROZEN' ? 'warning' : 'default'} />
          <Chip variant="outlined" label={project.myRole ? ROLE_LABELS[project.myRole] : 'Administrator (read-only)'} />
          <Chip variant="outlined" label={project.autonomyMode === 'AUTONOMOUS' ? 'Fully autonomous' : 'Approval-based'} />
        </Stack>
      </Box>
      {project.state === 'FROZEN' && (
        <Alert severity="warning">The Owner's account was deactivated. Agent work is blocked until an administrator assigns a new Owner.</Alert>
      )}
      {!project.ai.available && project.ai.reason && (
        <Alert severity="info">AI actions are unavailable: {project.ai.reason}</Alert>
      )}
      <Box sx={{ display: 'flex', gap: 3, alignItems: 'flex-start' }}>
        <Paper variant="outlined" sx={{ minWidth: 220 }}>
          <List component="nav" aria-label="Project sections" dense>
            {visible.map((s) => (
              <ListItemButton key={s.key} component={RouterLink} to={`/projects/${id}/${s.key}`} selected={s.key === section}>
                <ListItemText primary={s.label} />
              </ListItemButton>
            ))}
            <ListSubheader component="div">Project</ListSubheader>
            {management.map((s) => (
              <ListItemButton key={s.key} component={RouterLink} to={`/projects/${id}/${s.key}`} selected={s.key === section}>
                <ListItemText primary={s.label} />
              </ListItemButton>
            ))}
          </List>
        </Paper>
        <Box sx={{ flexGrow: 1, minWidth: 0 }}>
          {section === 'overview' && <OverviewSection project={project} etag={etag} />}
          {section === 'members' && <MembersSection project={project} />}
          {section === 'settings' && <SettingsSection project={project} />}
          {section === 'approvals' && <ApprovalsSection project={project} />}
          {section === 'cloud-ai' && <CloudAiSection project={project} />}
          {section === 'documents' && <DocumentsSection project={project} />}
          {section === 'requirements' && <RequirementsSection project={project} />}
          {section === 'clarifications' && <ClarificationsSection project={project} />}
          {section === 'architecture' && <ArchitectureSection project={project} />}
          {section === 'development' && <DevelopmentSection project={project} />}
          {section === 'activity' && <ActivitySection project={project} />}
          {section === 'development' && <Box sx={{ mb: 2 }}><RunsPanel project={project} kind="BUILD" /></Box>}
          {section === 'testing' && <Box sx={{ mb: 2 }}><RunsPanel project={project} kind="TEST" /></Box>}
          {section === 'testing' && <TestingSection project={project} />}
          {section === 'defects' && <DefectsSection project={project} />}
          {section === 'security' && <SecuritySection project={project} />}
          {section === 'generated' && <GeneratedDocumentsSection project={project} />}
          {section === 'traceability' && <TraceabilitySection project={project} />}
          {section === 'release' && <ReleaseSection project={project} />}
          {current.arrivesIn && (
            <Paper variant="outlined" sx={{ p: 3 }}>
              <Typography variant="h5" component="h2" gutterBottom>{current.label}</Typography>
              <Typography color="text.secondary">
                {section === 'development' || section === 'testing'
                  ? `Manual runs are available above. The rest of this section is delivered with increment ${current.arrivesIn}.`
                  : `This section is delivered with increment ${current.arrivesIn}. Your access to it is already in place.`}
              </Typography>
            </Paper>
          )}
        </Box>
      </Box>
    </Stack>
  );
}
