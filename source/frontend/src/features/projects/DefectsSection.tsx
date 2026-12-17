import {
  Alert,
  Box,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Link,
  MenuItem,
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
import { useState, type ChangeEvent } from 'react';
import {
  DEFECT_STATUSES,
  defectsApi,
  SEVERITIES,
  STATUS_TEXT,
  type Available,
  type Defect,
  type DefectStatus,
  type Filter,
  type NewDefect,
  type Severity,
} from '../../api/defects';
import { projectsApi, type Project } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { GatedButton } from './Unavailable';

const SEVERITY_COLOR: Record<Severity, 'error' | 'warning' | 'info' | 'default'> = {
  CRITICAL: 'error', HIGH: 'error', MEDIUM: 'warning', LOW: 'info', INFORMATIONAL: 'default',
};

const NEEDS_TEXT: Record<Available['needs'], string> = {
  NOTHING: '',
  ASSIGNEE: 'Choose the Developer it is assigned to.',
  COMMENT: 'Say why.',
  JUSTIFICATION: 'Give the justification.',
  FIX_COMMIT: 'Give the commit that fixes it; it must be in the project repository.',
  BUILD_WITH_FIX: '',
  PASSING_RETEST: 'Choose a passing re-execution of a linked test case recorded after the fix (record it under Testing first).',
  FAILING_RETEST: 'Choose a failing re-execution of a linked test case recorded after the fix (record it under Testing first).',
};

const lower = (s: string) => s.replaceAll('_', ' ').toLowerCase();

/**
 * Defects (FR-DEF-001..007): the register with filters and export, and each defect's details, links,
 * history and the transitions the user may take. The server decides every transition; the buttons
 * shown are those it says the user may take or propose to the Owner.
 */
export function DefectsSection({ project }: { project: Project }) {
  const [status, setStatus] = useState<string[]>([]);
  const [severity, setSeverity] = useState<string[]>([]);
  const [q, setQ] = useState('');
  const filter: Filter = { status, severity, q: q.trim() || undefined };
  const list = useQuery({
    queryKey: ['defects', project.id, filter], queryFn: () => defectsApi.list(project.id, filter), refetchOnMount: 'always',
  });
  const [selected, setSelected] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);

  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 2 }}>
        <Typography variant="h5" component="h2">Defects</Typography>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
          <Typography variant="body2">Export:</Typography>
          <Link href={defectsApi.exportUrl(project.id, 'xlsx', filter)}>Excel</Link>
          <Link href={defectsApi.exportUrl(project.id, 'csv', filter)}>CSV</Link>
          <GatedButton project={project} op="DEFECT_RAISE" variant="contained" onClick={() => setCreating(true)}>Raise a defect</GatedButton>
        </Stack>
      </Stack>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mb: 2 }}>
        <TextField select label="Status" value={status} sx={{ minWidth: 180 }}
          slotProps={{ select: { multiple: true, renderValue: (v) => (v as DefectStatus[]).map((s) => STATUS_TEXT[s]).join(', ') } }}
          onChange={(e) => setStatus(e.target.value as unknown as string[])}>
          {DEFECT_STATUSES.map((s) => <MenuItem key={s} value={s}>{STATUS_TEXT[s]}</MenuItem>)}
        </TextField>
        <TextField select label="Severity" value={severity} sx={{ minWidth: 160 }}
          slotProps={{ select: { multiple: true, renderValue: (v) => (v as string[]).map(lower).join(', ') } }}
          onChange={(e) => setSeverity(e.target.value as unknown as string[])}>
          {SEVERITIES.map((s) => <MenuItem key={s} value={s}>{lower(s)}</MenuItem>)}
        </TextField>
        <TextField label="Search" value={q} onChange={(e) => setQ(e.target.value)} />
      </Stack>
      {list.isPending && <Typography>Loading…</Typography>}
      {list.error && <Alert severity="error">{errorMessage(list.error)}</Alert>}
      {list.data && list.data.length === 0 && <Typography color="text.secondary">No defects.</Typography>}
      {list.data && list.data.length > 0 && (
        <Table size="small" aria-label="Defects">
          <TableHead>
            <TableRow>
              <TableCell>Defect</TableCell><TableCell>Title</TableCell><TableCell>Severity</TableCell><TableCell>Status</TableCell>
              <TableCell>Source</TableCell><TableCell>Updated</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {list.data.map((d) => (
              <TableRow key={d.id} hover sx={{ cursor: 'pointer' }} onClick={() => setSelected(d.id)}>
                <TableCell>{d.defectKey}</TableCell>
                <TableCell>{d.title}</TableCell>
                <TableCell><Chip size="small" color={SEVERITY_COLOR[d.severity]} label={lower(d.severity)} /></TableCell>
                <TableCell>{STATUS_TEXT[d.status]}</TableCell>
                <TableCell>{d.source === 'TEST_EXECUTION' ? 'test execution' : lower(d.source)}</TableCell>
                <TableCell>{new Date(d.updatedAt).toLocaleString()}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {selected && <DefectDialog project={project} defectId={selected} onClose={() => setSelected(null)} />}
      {creating && <RaiseDefectDialog project={project} onClose={() => setCreating(false)} />}
    </Paper>
  );
}

/** Raises a defect by hand, or from a failed execution when {@code executionId} is given (FR-TST-009). */
export function RaiseDefectDialog({ project, executionId, onClose, onRaised }: {
  project: Project; executionId?: string; onClose: () => void; onRaised?: (d: Defect) => void;
}) {
  const queryClient = useQueryClient();
  const [form, setForm] = useState<NewDefect>({ severity: 'MEDIUM', executionId });
  const [requirements, setRequirements] = useState('');
  const set = (k: keyof NewDefect) => (e: ChangeEvent<HTMLInputElement>) => setForm({ ...form, [k]: e.target.value });
  const create = useMutation({
    mutationFn: () => defectsApi.create(project.id, {
      ...form, requirementKeys: requirements.split(',').map((s) => s.trim()).filter(Boolean),
    }),
    onSuccess: (d) => {
      queryClient.invalidateQueries({ queryKey: ['defects', project.id] });
      onRaised?.(d);
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} maxWidth="sm" fullWidth aria-labelledby="raise-title">
      <DialogTitle id="raise-title">{executionId ? 'Raise a defect from this execution' : 'Raise a defect'}</DialogTitle>
      <DialogContent>
        <Stack spacing={1.5} sx={{ mt: 1 }}>
          {executionId && (
            <Typography variant="body2" color="text.secondary">
              Empty fields are filled from the execution and its test case; the defect is linked to the case, the execution,
              its run and commit, and the case's requirements.
            </Typography>
          )}
          {create.error && <Alert severity="error">{errorMessage(create.error)}</Alert>}
          <TextField select label="Severity" value={form.severity} onChange={set('severity')}>
            {SEVERITIES.map((s) => <MenuItem key={s} value={s}>{lower(s)}</MenuItem>)}
          </TextField>
          <TextField label="Title" value={form.title ?? ''} onChange={set('title')} required={!executionId} />
          <TextField label="Description" value={form.description ?? ''} onChange={set('description')} multiline minRows={2} />
          <TextField label="Steps to reproduce" value={form.stepsToReproduce ?? ''} onChange={set('stepsToReproduce')} multiline minRows={2} />
          <TextField label="Expected result" value={form.expected ?? ''} onChange={set('expected')} />
          <TextField label="Actual result" value={form.actual ?? ''} onChange={set('actual')} />
          <TextField label="Environment" value={form.environment ?? ''} onChange={set('environment')} />
          <TextField label="Requirements" helperText="Keys from the approved baseline, separated by commas" value={requirements}
            onChange={(e) => setRequirements(e.target.value)} />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" onClick={() => create.mutate()} disabled={create.isPending}>Raise</Button>
      </DialogActions>
    </Dialog>
  );
}

function DefectDialog({ project, defectId, onClose }: { project: Project; defectId: string; onClose: () => void }) {
  const queryClient = useQueryClient();
  const detail = useQuery({ queryKey: ['defect', defectId], queryFn: () => defectsApi.detail(defectId) });
  const members = useQuery({ queryKey: ['members', project.id], queryFn: () => projectsApi.members(project.id) });
  const [action, setAction] = useState<Available | null>(null);
  const [comment, setComment] = useState('');
  const [assignee, setAssignee] = useState('');
  const [fixCommit, setFixCommit] = useState('');
  const [execution, setExecution] = useState('');
  const [linkType, setLinkType] = useState('TEST_CASE');
  const [linkTarget, setLinkTarget] = useState('');
  const [decision, setDecision] = useState('');
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['defect', defectId] });
    queryClient.invalidateQueries({ queryKey: ['defects', project.id] });
  };
  const transition = useMutation({
    mutationFn: (a: Available) => defectsApi.transition(defectId, {
      to: a.to, comment: comment || undefined, assigneeId: assignee || undefined, fixCommit: fixCommit || undefined,
      executionId: execution || undefined,
    }),
    onSuccess: () => { setAction(null); setComment(''); setExecution(''); setFixCommit(''); refresh(); },
  });
  const decide = useMutation({
    mutationFn: (approve: boolean) => defectsApi.decide(defectId, approve, decision),
    onSuccess: () => { setDecision(''); refresh(); },
  });
  const link = useMutation({
    mutationFn: () => defectsApi.link(defectId, linkType, linkTarget),
    onSuccess: () => { setLinkTarget(''); refresh(); },
  });
  const nameOf = (id: string | null) => members.data?.find((m) => m.userId === id)?.displayName ?? (id ? 'a former member' : '—');
  const canDecide = project.allowedOperations.includes('DEFECT_OWNER_DECIDE');
  const canLink = project.allowedOperations.includes('DEFECT_RAISE') || project.allowedOperations.includes('DEFECT_FIX');

  if (!detail.data) {
    return (
      <Dialog open onClose={onClose}><DialogContent>
        {detail.error ? <Alert severity="error">{errorMessage(detail.error)}</Alert> : <Typography>Loading…</Typography>}
      </DialogContent></Dialog>
    );
  }
  const { defect: d, links, history, requests, available, retestCandidates } = detail.data;
  const pending = requests.find((r) => r.status === 'PENDING');
  return (
    <Dialog open onClose={onClose} maxWidth="md" fullWidth aria-labelledby="defect-title">
      <DialogTitle id="defect-title">{d.defectKey} — {d.title}</DialogTitle>
      <DialogContent>
        <Stack spacing={1.5}>
          <Stack direction="row" spacing={1}>
            <Chip size="small" color={SEVERITY_COLOR[d.severity]} label={lower(d.severity)} />
            <Chip size="small" label={STATUS_TEXT[d.status]} />
            <Chip size="small" variant="outlined" label={`Assignee: ${nameOf(d.assigneeId)}`} />
            {d.fixCommit && <Chip size="small" variant="outlined" label={`Fix ${d.fixCommit.slice(0, 10)}`} />}
          </Stack>
          {d.description && <Typography sx={{ whiteSpace: 'pre-wrap' }}>{d.description}</Typography>}
          {d.stepsToReproduce && (
            <Box><Typography><strong>Steps to reproduce</strong></Typography>
              <Typography sx={{ whiteSpace: 'pre-wrap' }}>{d.stepsToReproduce}</Typography></Box>
          )}
          {d.expected && <Typography><strong>Expected:</strong> {d.expected}</Typography>}
          {d.actual && <Typography sx={{ whiteSpace: 'pre-wrap' }}><strong>Actual:</strong> {d.actual}</Typography>}
          {d.environment && <Typography><strong>Environment:</strong> {d.environment}</Typography>}

          {pending && (
            <Alert severity="info">
              A Tester asked the Owner to mark this defect {STATUS_TEXT[pending.targetStatus].toLowerCase()}: {pending.justification}
              {canDecide && (
                <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mt: 1 }}>
                  <TextField size="small" label="Decision comment" value={decision} onChange={(e) => setDecision(e.target.value)} />
                  <Button variant="contained" onClick={() => decide.mutate(true)} disabled={decide.isPending}>Approve</Button>
                  <Button color="error" onClick={() => decide.mutate(false)} disabled={decide.isPending}>Reject</Button>
                </Stack>
              )}
              {decide.error && <Typography color="error">{errorMessage(decide.error)}</Typography>}
            </Alert>
          )}

          {available.length > 0 && (
            <Box>
              <Typography variant="h6" component="h3">Next steps</Typography>
              <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
                {available.map((a) => (
                  <Button key={a.to} variant={action?.to === a.to ? 'contained' : 'outlined'} onClick={() => setAction(a)}>
                    {a.request ? `Ask the Owner: ${STATUS_TEXT[a.to]}` : STATUS_TEXT[a.to]}
                  </Button>
                ))}
              </Stack>
              {action && (
                <Box component="form" aria-label={`Move to ${STATUS_TEXT[action.to]}`} sx={{ mt: 1 }}
                  onSubmit={(e) => { e.preventDefault(); transition.mutate(action); }}>
                  {NEEDS_TEXT[action.needs] && <Typography variant="body2" color="text.secondary">{NEEDS_TEXT[action.needs]}</Typography>}
                  {transition.error && <Alert severity="error" sx={{ my: 1 }}>{errorMessage(transition.error)}</Alert>}
                  <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mt: 1 }}>
                    {action.needs === 'ASSIGNEE' && (
                      <TextField select label="Assignee" value={assignee} onChange={(e) => setAssignee(e.target.value)} sx={{ minWidth: 200 }}>
                        {(members.data ?? []).filter((m) => m.active && m.role !== 'VIEWER').map((m) => (
                          <MenuItem key={m.userId} value={m.userId}>{m.displayName} ({m.username})</MenuItem>
                        ))}
                      </TextField>
                    )}
                    {action.needs === 'FIX_COMMIT' && (
                      <TextField label="Fix commit" value={fixCommit} onChange={(e) => setFixCommit(e.target.value)} />
                    )}
                    {(action.needs === 'PASSING_RETEST' || action.needs === 'FAILING_RETEST') && (
                      <TextField select label="Re-execution" value={execution} onChange={(e) => setExecution(e.target.value)} sx={{ minWidth: 320 }}>
                        {retestCandidates.filter((x) => x.status === (action.needs === 'PASSING_RETEST' ? 'PASS' : 'FAIL')).map((x) => (
                          <MenuItem key={x.id} value={x.id}>
                            {x.caseKey} {x.status.toLowerCase()} · {new Date(x.executedAt).toLocaleString()}{x.environment ? ` · ${x.environment}` : ''}
                          </MenuItem>
                        ))}
                      </TextField>
                    )}
                    <TextField label={action.needs === 'JUSTIFICATION' ? 'Justification' : 'Comment'} value={comment}
                      onChange={(e) => setComment(e.target.value)} sx={{ flexGrow: 1 }} />
                    <Button type="submit" variant="contained" disabled={transition.isPending}>
                      {action.request ? 'Send to the Owner' : 'Confirm'}
                    </Button>
                  </Stack>
                </Box>
              )}
            </Box>
          )}

          <Typography variant="h6" component="h3">Links</Typography>
          {links.length === 0 ? <Typography color="text.secondary">No links.</Typography> : (
            <Table size="small" aria-label="Links">
              <TableBody>
                {links.map((l) => (
                  <TableRow key={l.id}>
                    <TableCell>{lower(l.linkType)}</TableCell>
                    <TableCell sx={{ fontFamily: 'monospace' }}>{l.target}</TableCell>
                    <TableCell>{l.label}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
          {canLink && (
            <Box component="form" aria-label="Add a link" onSubmit={(e) => { e.preventDefault(); link.mutate(); }}>
              {link.error && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(link.error)}</Alert>}
              <Stack direction="row" spacing={1}>
                <TextField select size="small" label="Link type" value={linkType} onChange={(e) => setLinkType(e.target.value)} sx={{ minWidth: 150 }}>
                  {['REQUIREMENT', 'TEST_CASE', 'EXECUTION', 'COMMIT', 'RUN'].map((t) => <MenuItem key={t} value={t}>{lower(t)}</MenuItem>)}
                </TextField>
                <TextField size="small" label="Target" value={linkTarget} onChange={(e) => setLinkTarget(e.target.value)} />
                <Button type="submit" disabled={!linkTarget || link.isPending}>Link</Button>
              </Stack>
            </Box>
          )}

          <Typography variant="h6" component="h3">History</Typography>
          <Table size="small" aria-label="History">
            <TableBody>
              {history.map((h) => (
                <TableRow key={h.id}>
                  <TableCell>{new Date(h.at).toLocaleString()}</TableCell>
                  <TableCell>{h.from ? `${STATUS_TEXT[h.from]} → ` : ''}{STATUS_TEXT[h.to]}</TableCell>
                  <TableCell>
                    {h.actorKind === 'SYSTEM' ? 'Platform' : h.actorKind === 'AGENT'
                      ? `${lower(h.agentRole ?? '')} agent for ${nameOf(h.actorId)}` : nameOf(h.actorId)}
                  </TableCell>
                  <TableCell>{h.comment}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </Stack>
      </DialogContent>
      <DialogActions><Button onClick={onClose}>Close</Button></DialogActions>
    </Dialog>
  );
}
