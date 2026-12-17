import {
  Alert,
  Box,
  Button,
  Chip,
  Link,
  List,
  ListItem,
  ListItemText,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink } from 'react-router';
import { STAGES, type Project } from '../../api/projects';
import {
  AVAILABILITY_LABELS,
  orchestrationApi,
  STAGE_STATUS_LABELS,
  type ExecutionView,
  type PreflightReport,
} from '../../api/orchestration';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const PRE_BASELINE = ['DRAFT', 'ANALYSIS', 'CLARIFICATION', 'BASELINE_PENDING'];
const stageLabel = (key: string) => STAGES.find((s) => s.key === key)?.label ?? key;

const STATUS_TEXT: Record<string, string> = {
  RUNNING: 'Running',
  PAUSED: 'Paused',
  WAITING_APPROVAL: 'Waiting for a checkpoint decision',
  COMPLETED: 'Target scope finished',
};

/**
 * The delivery plan and its execution (FR-ORC-001..016): ask the Orchestrator for a plan, review
 * the pre-flight check, start, pause and resume, follow stages and tasks, and read the delivery
 * summary. The engine decides what runs; this panel only shows and asks.
 */
export function ExecutionPanel({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const can = (op: string) => project.allowedOperations.includes(op);
  const [goal, setGoal] = useState('');
  const [preflight, setPreflight] = useState<PreflightReport | null>(null);
  const [planning, setPlanning] = useState(false);

  const execution = useQuery({
    queryKey: ['execution', project.id],
    queryFn: () => orchestrationApi.execution(project.id),
    refetchInterval: (q) => (isActive(q.state.data) ? 4000 : false),
  });
  const plan = useQuery({
    queryKey: ['plan', project.id],
    queryFn: () => orchestrationApi.plan(project.id),
    refetchInterval: planning || isActive(execution.data) ? 4000 : false,
  });
  const implementation = useQuery({
    queryKey: ['implementation-plan', project.id],
    queryFn: () => orchestrationApi.implementationPlan(project.id),
  });
  const summary = useQuery({
    queryKey: ['delivery-summary', project.id],
    queryFn: () => orchestrationApi.deliverySummary(project.id),
    enabled: execution.data?.state?.status === 'COMPLETED',
  });

  const refresh = () => {
    for (const key of ['execution', 'plan', 'implementation-plan', 'delivery-summary', 'project']) {
      queryClient.invalidateQueries({ queryKey: [key, project.id] });
    }
  };
  const requestPlan = useMutation({
    mutationFn: () => orchestrationApi.requestPlan(project.id, goal.trim()),
    onSuccess: () => { setPlanning(true); setGoal(''); window.setTimeout(() => setPlanning(false), 120_000); },
  });
  const check = useMutation({ mutationFn: () => orchestrationApi.preflight(project.id), onSuccess: setPreflight });
  const confirm = useMutation({
    mutationFn: () => orchestrationApi.confirm(project.id),
    onSuccess: (report) => { setPreflight(report); refresh(); },
  });
  const control = useMutation({
    mutationFn: (action: 'pause' | 'resume') =>
      action === 'pause' ? orchestrationApi.pause(project.id) : orchestrationApi.resume(project.id),
    onSuccess: refresh,
  });

  if (PRE_BASELINE.includes(project.state)) {
    return (
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3">Delivery plan</Typography>
        <Typography color="text.secondary">Planning starts once the requirements baseline is approved (BR-22).</Typography>
      </Paper>
    );
  }

  const state = execution.data?.state ?? null;
  const tasks = plan.data?.tasks ?? [];
  const mutationError = requestPlan.error ?? check.error ?? confirm.error ?? control.error;

  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack spacing={2}>
        <Typography variant="h6" component="h3">Delivery plan and execution</Typography>
        {mutationError ? <Alert severity="error">{errorMessage(mutationError)}</Alert> : null}
        {execution.error ? <Alert severity="error">{errorMessage(execution.error)}</Alert> : null}

        {state && (
          <Stack spacing={1}>
            <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }} useFlexGap>
              <Chip label={STATUS_TEXT[state.status] ?? state.status}
                color={state.status === 'PAUSED' ? 'warning' : state.status === 'COMPLETED' ? 'success' : 'primary'} />
              {state.fixCycles > 0 && <Chip variant="outlined" label={`Fix cycles: ${state.fixCycles} of ${project.settings.cycleLimit}`} />}
              {can('EXECUTION_CONTROL') && state.status === 'RUNNING' && (
                <Button size="small" variant="outlined" onClick={() => control.mutate('pause')} disabled={control.isPending}>Pause</Button>
              )}
              {can('EXECUTION_CONTROL') && state.status === 'PAUSED' && (
                <Button size="small" variant="contained" onClick={() => control.mutate('resume')} disabled={control.isPending}>Resume</Button>
              )}
            </Stack>
            {state.pauseReason && state.status === 'PAUSED' && <Alert severity="warning">{state.pauseReason}</Alert>}
            {state.status === 'WAITING_APPROVAL' && (
              <Alert severity="info">
                The {state.pendingCheckpoint?.replaceAll('_', ' ').toLowerCase()} checkpoint waits for a decision.{' '}
                <Link component={RouterLink} to={`/projects/${project.id}/approvals`}>Open approvals</Link>
              </Alert>
            )}
            <Box component="ul" aria-label="Stages" sx={{ display: 'flex', gap: 1, flexWrap: 'wrap', listStyle: 'none', p: 0, m: 0 }}>
              {(execution.data?.stages ?? []).map((s) => (
                <li key={s.stage}>
                  <Chip size="small" variant={s.status === 'COMPLETE' ? 'filled' : 'outlined'}
                    color={s.status === 'BLOCKED' ? 'error' : s.status === 'NOT_PERFORMED' ? 'default' : s.status === 'COMPLETE' ? 'success' : 'primary'}
                    label={`${stageLabel(s.stage)}: ${STAGE_STATUS_LABELS[s.status] ?? s.status}`} title={s.reason ?? undefined} />
                </li>
              ))}
            </Box>
          </Stack>
        )}

        {plan.data?.plan ? (
          <Box>
            <Typography variant="subtitle1">Plan v{plan.data.plan.version}: {plan.data.plan.goal}</Typography>
            {plan.data.plan.summary && <Typography color="text.secondary">{plan.data.plan.summary}</Typography>}
          </Box>
        ) : (
          !plan.isPending && <Typography color="text.secondary">No plan yet.</Typography>
        )}

        {tasks.length > 0 && (
          <Table size="small" aria-label="Plan tasks">
            <TableHead>
              <TableRow>
                <TableCell>Task</TableCell>
                <TableCell>Stage</TableCell>
                <TableCell>Kind</TableCell>
                <TableCell>Title</TableCell>
                <TableCell>Depends on</TableCell>
                <TableCell>Requirements</TableCell>
                <TableCell>Status</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {tasks.filter((t) => t.status !== 'SUPERSEDED').map((t) => (
                <TableRow key={t.key}>
                  <TableCell>{t.key}</TableCell>
                  <TableCell>{stageLabel(t.stage)}</TableCell>
                  <TableCell>{t.kind.toLowerCase()}</TableCell>
                  <TableCell title={t.description}>{t.title}{t.result ? <Typography variant="caption" color="text.secondary" sx={{ display: "block" }}>{t.result}</Typography> : null}</TableCell>
                  <TableCell>{t.dependsOn.join(', ') || '—'}</TableCell>
                  <TableCell>{t.requirementKeys.join(', ') || '—'}</TableCell>
                  <TableCell>{t.status.toLowerCase()}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}

        <UnavailableNote project={project} op="PLAN_CREATE" action="Planning" />
        {can('PLAN_CREATE') && state?.status !== 'RUNNING' && state?.status !== 'WAITING_APPROVAL' && (
          <Stack spacing={1} sx={{ maxWidth: 640 }}>
            <TextField label={plan.data?.plan ? 'Ask for a revised plan' : 'What should the plan achieve?'} multiline minRows={2}
              value={goal} onChange={(e) => setGoal(e.target.value)} />
            <Button variant="outlined" sx={{ alignSelf: 'flex-start' }} disabled={!goal.trim() || requestPlan.isPending}
              onClick={() => requestPlan.mutate()}>Ask the Orchestrator for a plan</Button>
            {planning && <Typography variant="body2" color="text.secondary">The Orchestrator is planning; its session is in Activity.</Typography>}
          </Stack>
        )}

        {plan.data?.plan && can('PLAN_READ') && state?.status !== 'COMPLETED' && (
          <Stack spacing={1}>
            {(!state || state.status === 'PAUSED') && (
              <Button variant="outlined" sx={{ alignSelf: 'flex-start' }} onClick={() => check.mutate()} disabled={check.isPending}>
                Run the pre-flight check
              </Button>
            )}
            {preflight && (!state || state.status === 'PAUSED') && (
              <Box>
                <List dense aria-label="Pre-flight check">
                  {preflight.stages.map((s) => (
                    <ListItem key={s.stage} disableGutters>
                      <ListItemText primary={`${stageLabel(s.stage)} — ${AVAILABILITY_LABELS[s.status] ?? s.status}`}
                        secondary={s.reason ?? undefined} />
                    </ListItem>
                  ))}
                </List>
                {preflight.blocker && <Alert severity="warning">{preflight.blocker}</Alert>}
                {can('EXECUTION_CONTROL') && preflight.canStart && !state && (
                  <Button variant="contained" onClick={() => confirm.mutate()} disabled={confirm.isPending}>Confirm and start</Button>
                )}
              </Box>
            )}
          </Stack>
        )}

        {implementation.data && (
          <Box>
            <Typography variant="subtitle1">Implementation plan v{implementation.data.version}</Typography>
            <Typography color="text.secondary">{implementation.data.summary}</Typography>
            <List dense aria-label="Implementation plan items">
              {implementation.data.items.map((i) => (
                <ListItem key={i.key} disableGutters>
                  <ListItemText primary={`${i.key} ${i.title}`} secondary={`${i.requirementKeys.join(', ')}${i.description ? ` — ${i.description}` : ''}`} />
                </ListItem>
              ))}
            </List>
          </Box>
        )}

        {summary.data && (
          <Box role="group" aria-label="Delivery summary">
            <Typography variant="subtitle1">Delivery summary</Typography>
            <Typography>Performed: {summary.data.performed.map(stageLabel).join(', ') || 'none'}</Typography>
            {summary.data.notPerformed.length > 0 && (
              <Typography>Not performed: {summary.data.notPerformed.join('; ')}</Typography>
            )}
            <Alert severity={summary.data.notPerformed.length > 0 ? 'warning' : 'success'} sx={{ mt: 1 }}>{summary.data.releaseNote}</Alert>
            <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
              Repository head {summary.data.evidence.repositoryHead?.slice(0, 12) ?? '—'} · pull requests {summary.data.evidence.pullRequests}
              {' · '}open defects {summary.data.openDefects.length} · open security findings{' '}
              {summary.data.openFindings.filter((f) => f.confirmed).length}
              {summary.data.openFindings.some((f) => !f.confirmed)
                && ` (+${summary.data.openFindings.filter((f) => !f.confirmed).length} AI review awaiting confirmation)`}
            </Typography>
          </Box>
        )}
      </Stack>
    </Paper>
  );
}

function isActive(view: ExecutionView | undefined): boolean {
  return view?.state?.status === 'RUNNING' || view?.state?.status === 'WAITING_APPROVAL';
}
