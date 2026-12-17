import {
  Alert,
  Box,
  Button,
  Dialog,
  DialogContent,
  DialogTitle,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import type { LiveEvent } from '../../api/agents';
import { useProjectEvents } from '../../hooks/useProjectEvents';
import { executionApi, type Run } from '../../api/execution';
import type { Project } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { GatedButton } from './Unavailable';
import { jobsApi } from '../../api/jobs';

const OUTCOME_LABELS: Record<string, string> = {
  EXITED: 'Finished',
  TIMED_OUT: 'Timed out',
  LIMIT_EXCEEDED: 'Resource limit hit',
  CANCELLED: 'Cancelled',
  INFRASTRUCTURE_ERROR: 'Execution host error',
};

function outcome(run: Run): string {
  if (run.status !== 'FINISHED') return run.status === 'RUNNING' ? 'Running…' : 'Queued';
  const label = OUTCOME_LABELS[run.outcome ?? ''] ?? run.outcome ?? '';
  return run.outcome === 'EXITED' ? `${label} (exit ${run.exitCode})` : label;
}

/** Manual build and test runs in sandboxes, without AI (FR-EXE-014), with their evidence (FR-EXE-011). */
export function RunsPanel({ project, kind }: { project: Project; kind: 'BUILD' | 'TEST' }) {
  const queryClient = useQueryClient();
  const runs = useQuery({
    queryKey: ['runs', project.id],
    queryFn: () => executionApi.runs(project.id),
    refetchInterval: (q) => (q.state.data?.some((r) => r.status !== 'FINISHED') ? 2000 : false),
  });
  const [logRun, setLogRun] = useState<Run | null>(null);
  const [liveRun, setLiveRun] = useState<Run | null>(null);
  const commands = kind === 'BUILD' ? project.settings.buildCommands : project.settings.testCommands;
  const start = useMutation({
    mutationFn: () => (kind === 'BUILD' ? executionApi.startBuild(project.id) : executionApi.startTests(project.id)),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['runs', project.id] }),
  });
  // A run stopped by the execution host or cancelled failed its job; retrying runs it again as a new run and
  // keeps this one with its log and evidence (ERR-13). An exit code, a timeout or a limit is a result (ERR-08).
  const retry = useMutation({
    mutationFn: (jobId: string) => jobsApi.retry(jobId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['runs', project.id] }),
  });
  const mine = runs.data?.filter((r) => r.kind === kind) ?? [];
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
        <Typography variant="h6" component="h3" sx={{ flexGrow: 1 }}>{kind === 'BUILD' ? 'Builds' : 'Test runs'}</Typography>
        <GatedButton project={project} op={kind === 'BUILD' ? 'BUILD_RUN' : 'TEST_EXECUTE'} variant="contained"
          disabled={start.isPending || commands.length === 0} onClick={() => start.mutate()}>
          {kind === 'BUILD' ? 'Run build' : 'Run tests'}
        </GatedButton>
      </Box>
      {commands.length === 0 && (
        <Typography color="text.secondary" gutterBottom>No {kind === 'BUILD' ? 'build' : 'test'} commands are configured in Settings.</Typography>
      )}
      {start.error ? <Alert severity="error">{errorMessage(start.error)}</Alert> : null}
      {retry.error ? <Alert severity="error">{errorMessage(retry.error)}</Alert> : null}
      {mine.length === 0 ? (
        <Typography color="text.secondary">No runs yet.</Typography>
      ) : (
        <Table size="small" aria-label={kind === 'BUILD' ? 'Builds' : 'Test runs'}>
          <TableHead>
            <TableRow>
              <TableCell>Started</TableCell>
              <TableCell>Result</TableCell>
              <TableCell>Duration</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {mine.map((r) => (
              <TableRow key={r.id}>
                <TableCell>{new Date(r.createdAt).toLocaleString()}</TableCell>
                <TableCell>{outcome(r)}</TableCell>
                <TableCell>{r.durationMs !== null ? `${(r.durationMs / 1000).toFixed(1)} s` : '—'}</TableCell>
                <TableCell>
                  {r.status === 'FINISHED' && <Button size="small" onClick={() => setLogRun(r)}>Output</Button>}
                  {r.status !== 'FINISHED' && r.jobId && <Button size="small" onClick={() => setLiveRun(r)}>Live output</Button>}
                  {r.status === 'FINISHED' && (r.outcome === 'INFRASTRUCTURE_ERROR' || r.outcome === 'CANCELLED') && r.jobId && (
                    <Button size="small" disabled={retry.isPending} onClick={() => retry.mutate(r.jobId as string)}>Retry</Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {logRun && <LogDialog run={logRun} onClose={() => setLogRun(null)} />}
      {liveRun && <LiveOutputDialog projectId={project.id} run={runs.data?.find((r) => r.id === liveRun.id) ?? liveRun}
        onClose={() => setLiveRun(null)} />}
    </Paper>
  );
}

function LogDialog({ run, onClose }: { run: Run; onClose: () => void }) {
  const log = useQuery({ queryKey: ['run-log', run.id], queryFn: () => executionApi.log(run.id) });
  const detail = useQuery({ queryKey: ['run', run.id], queryFn: () => executionApi.run(run.id) });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>Run output</DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          {run.detail && <Typography color="text.secondary">{run.detail}</Typography>}
          <Box component="pre" role="region" aria-label="Output text" sx={{ bgcolor: 'grey.100', p: 2, maxHeight: 400, overflow: 'auto', fontSize: 13 }}>
            {log.data ?? 'Loading…'}
          </Box>
          <Typography variant="subtitle2">Evidence</Typography>
          {detail.data?.evidence.map((e) => (
            <Typography key={e.name} variant="body2" sx={{ fontFamily: 'monospace' }}>
              {e.name} · {e.sizeBytes} bytes · SHA-256 {e.sha256}
            </Typography>
          ))}
        </Stack>
      </DialogContent>
    </Dialog>
  );
}

/**
 * Output of a running sandbox as it arrives (FR-EXE-011): the run's job events of type "output" on the
 * project event stream, replayed from the start of the stream so earlier lines are shown too.
 */
function LiveOutputDialog({ projectId, run, onClose }: { projectId: string; run: Run; onClose: () => void }) {
  const [lines, setLines] = useState<string[]>([]);
  const connected = useProjectEvents(projectId, (e: LiveEvent) => {
    if (e.jobId === run.jobId && e.type === 'output' && typeof e.payload.line === 'string') {
      const line = e.payload.line;
      setLines((prev) => (prev.length >= 5000 ? [...prev.slice(1), line] : [...prev, line]));
    }
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>Live output</DialogTitle>
      <DialogContent>
        <Typography color="text.secondary" gutterBottom>
          {run.status === 'FINISHED' ? `Finished: ${outcome(run)}` : connected ? 'Streaming…' : 'Connecting…'}
        </Typography>
        <Box component="pre" role="log" aria-label="Live output text" aria-live="polite"
          sx={{ bgcolor: 'grey.100', p: 2, maxHeight: 400, overflow: 'auto', fontSize: 13 }}>
          {lines.length === 0 ? 'Waiting for output…' : lines.join('\n')}
        </Box>
      </DialogContent>
    </Dialog>
  );
}
