import {
  Accordion,
  AccordionDetails,
  AccordionSummary,
  Alert,
  Box,
  Button,
  Chip,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import type { Project } from '../../api/projects';
import { orchestrationApi, type ArchitectureArtifact } from '../../api/orchestration';
import { errorMessage } from '../auth/AuthCard';

const CLASSIFICATION: Record<string, { label: string; color: 'success' | 'warning' | 'info' | 'error' }> = {
  CONFIRMED_REQUIREMENT: { label: 'Confirmed requirement', color: 'success' },
  ASSUMPTION: { label: 'Assumption', color: 'warning' },
  CONSTRAINT: { label: 'Constraint', color: 'info' },
  UNRESOLVED_DECISION: { label: 'Unresolved decision', color: 'error' },
};

const typeLabel = (t: string) => t.charAt(0) + t.slice(1).toLowerCase().replaceAll('_', ' ');

/**
 * The architecture (FR-ARC): the Architect agent's design artifacts with the statements each rests
 * on, their history, diagram sources, ADRs and change requests. Everything is read-only here;
 * changes come from the Architect and go through the ARCHITECTURE checkpoint where the mode asks.
 */
export function ArchitectureSection({ project }: { project: Project }) {
  const query = useQuery({ queryKey: ['architecture', project.id], queryFn: () => orchestrationApi.architecture(project.id) });
  if (query.isPending) return <Typography>Loading…</Typography>;
  if (query.error) return <Alert severity="error">{errorMessage(query.error)}</Alert>;
  const a = query.data;
  const open = a.changeRequests.filter((c) => c.status === 'OPEN');
  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h5" component="h2" gutterBottom>Architecture</Typography>
        {a.artifacts.length === 0 ? (
          <Typography color="text.secondary">
            No design artifacts yet. The Architect agent creates them when the ARCHITECTURE stage of the plan runs.
          </Typography>
        ) : (
          <Typography color="text.secondary">
            {a.artifacts.length} of {a.artifactTypes.length} artifact types · package {a.packageHash?.slice(0, 12)}
          </Typography>
        )}
        {open.length > 0 && (
          <Alert severity="warning" sx={{ mt: 1 }}>
            Open change requests: {open.map((c) => c.key).join(', ')}. Development waits for the Architect's answer.
          </Alert>
        )}
      </Paper>

      {a.artifacts.map((artifact) => (
        <ArtifactCard key={artifact.artifactType} projectId={project.id} artifact={artifact} />
      ))}

      {a.diagrams.length > 0 && (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h6" component="h3">Diagrams</Typography>
          <Typography variant="body2" color="text.secondary" gutterBottom>
            Shown as source; rendered diagrams arrive with the documents module (M15).
          </Typography>
          {a.diagrams.map((d) => (
            <Box key={d.id} sx={{ mb: 2 }}>
              <Typography variant="subtitle2">{d.title} · {d.format} · v{d.versionNo}</Typography>
              <Box component="pre" sx={{ bgcolor: 'action.hover', p: 1, overflowX: 'auto', fontSize: 13 }}>{d.source}</Box>
            </Box>
          ))}
        </Paper>
      )}

      {a.adrs.length > 0 && (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h6" component="h3" gutterBottom>Architecture decision records</Typography>
          {a.adrs.map((d) => (
            <Accordion key={d.key} disableGutters>
              <AccordionSummary>
                <Typography>{d.key} {d.title} <Chip size="small" label={d.status.toLowerCase()} sx={{ ml: 1 }} /></Typography>
              </AccordionSummary>
              <AccordionDetails>
                <Typography variant="subtitle2">Context</Typography><Typography sx={{ mb: 1 }}>{d.context}</Typography>
                <Typography variant="subtitle2">Decision</Typography><Typography sx={{ mb: 1 }}>{d.decision}</Typography>
                <Typography variant="subtitle2">Alternatives</Typography><Typography sx={{ mb: 1 }}>{d.alternatives}</Typography>
                <Typography variant="subtitle2">Consequences</Typography><Typography sx={{ mb: 1 }}>{d.consequences}</Typography>
                {d.requirementKeys.length > 0 && <Typography variant="body2">Requirements: {d.requirementKeys.join(', ')}</Typography>}
              </AccordionDetails>
            </Accordion>
          ))}
        </Paper>
      )}

      {a.changeRequests.length > 0 && (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h6" component="h3" gutterBottom>Change requests</Typography>
          <Table size="small" aria-label="Architecture change requests">
            <TableHead>
              <TableRow><TableCell>Key</TableCell><TableCell>Title</TableCell><TableCell>Status</TableCell><TableCell>Resolution</TableCell></TableRow>
            </TableHead>
            <TableBody>
              {a.changeRequests.map((c) => (
                <TableRow key={c.key}>
                  <TableCell>{c.key}</TableCell>
                  <TableCell title={c.description}>{c.title}</TableCell>
                  <TableCell>{c.status.toLowerCase()}</TableCell>
                  <TableCell>{c.resolution ?? '—'}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </Paper>
      )}
    </Stack>
  );
}

function ArtifactCard({ projectId, artifact }: { projectId: string; artifact: ArchitectureArtifact }) {
  const [history, setHistory] = useState(false);
  const versions = useQuery({
    queryKey: ['architecture-versions', projectId, artifact.artifactType],
    queryFn: () => orchestrationApi.artifactVersions(projectId, artifact.artifactType),
    enabled: history,
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
        <Typography variant="h6" component="h3">{typeLabel(artifact.artifactType)}: {artifact.title}</Typography>
        <Chip size="small" label={`v${artifact.version}`} />
      </Stack>
      <Box sx={{ whiteSpace: 'pre-wrap', my: 1 }}>{artifact.content}</Box>
      <Typography variant="subtitle2">Rests on</Typography>
      <Stack component="ul" spacing={0.5} sx={{ pl: 2, mt: 0.5 }}>
        {artifact.basis.map((b, i) => (
          <li key={i}>
            <Chip size="small" color={CLASSIFICATION[b.classification]?.color ?? 'default'}
              label={CLASSIFICATION[b.classification]?.label ?? b.classification} sx={{ mr: 1 }} />
            {b.statement}{b.requirementKeys && b.requirementKeys.length > 0 ? ` (${b.requirementKeys.join(', ')})` : ''}
          </li>
        ))}
      </Stack>
      <Button size="small" onClick={() => setHistory(!history)}>{history ? 'Hide history' : 'Show history'}</Button>
      {history && versions.data && (
        <Stack component="ol" spacing={0.5} sx={{ pl: 3 }} aria-label={`${typeLabel(artifact.artifactType)} versions`}>
          {versions.data.map((v) => (
            <li key={v.version}>v{v.version} · {new Date(v.createdAt).toLocaleString()} · {v.changeNote || v.title}</li>
          ))}
        </Stack>
      )}
    </Paper>
  );
}
