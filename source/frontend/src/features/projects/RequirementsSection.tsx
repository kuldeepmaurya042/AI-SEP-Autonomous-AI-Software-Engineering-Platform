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
  Tab,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Tabs,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink } from 'react-router';
import type { Project } from '../../api/projects';
import {
  PRIORITIES,
  REQUIREMENT_TYPES,
  requirementsApi,
  sourceLabel,
  type Baseline,
  type Change,
  type Requirement,
} from '../../api/requirements';
import { errorMessage } from '../auth/AuthCard';
import { diffWords } from './textDiff';
import { GatedButton, UnavailableNote } from './Unavailable';

const STATUS_LABELS: Record<string, string> = {
  PROPOSED: 'Proposed',
  CONFIRMED: 'Confirmed',
  REJECTED: 'Rejected',
  WITHDRAWN: 'Withdrawn',
};

const BASELINE_LABELS: Record<string, { label: string; color: 'default' | 'success' | 'warning' | 'error' | 'info' }> = {
  PENDING_APPROVAL: { label: 'Waiting for approval', color: 'info' },
  APPROVED: { label: 'Approved', color: 'success' },
  REJECTED: { label: 'Rejected', color: 'error' },
  WITHDRAWN: { label: 'Withdrawn (content changed)', color: 'warning' },
  SUPERSEDED: { label: 'Superseded', color: 'default' },
};

/** Starts the Requirements Analyst; the session's progress is shown under Activity (FR-REQ-020). */
export function AnalysisButton({ project, mode, label }: { project: Project; mode: 'EXTRACT' | 'FOLLOW_UP'; label: string }) {
  const [open, setOpen] = useState(false);
  const [instructions, setInstructions] = useState('');
  const [started, setStarted] = useState<string | null>(null);
  const run = useMutation({
    mutationFn: () => requirementsApi.analyse(project.id, mode, instructions),
    onSuccess: (s) => {
      setStarted(s.sessionId);
      setOpen(false);
      setInstructions('');
    },
  });
  if (!project.allowedOperations.includes('ANALYST_RUN')) return <UnavailableNote project={project} op="ANALYST_RUN" action={label} />;
  return (
    <>
      <Button variant="contained" onClick={() => setOpen(true)} disabled={!project.ai.available}
        title={project.ai.available ? undefined : project.ai.reason ?? undefined}>
        {label}
      </Button>
      {started && (
        <Alert severity="success" onClose={() => setStarted(null)}>
          The Requirements Analyst started. Follow it under <Link component={RouterLink} to={`/projects/${project.id}/activity`}>Activity</Link>;
          results appear here when it finishes.
        </Alert>
      )}
      <Dialog open={open} onClose={() => setOpen(false)} fullWidth maxWidth="sm">
        <DialogTitle>{label}</DialogTitle>
        <DialogContent>
          <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
            {mode === 'EXTRACT'
              ? 'The Analyst reads the project documents, proposes requirements with their sources and asks one consolidated set of clarification questions.'
              : 'The Analyst reviews your answers and asks follow-up questions only where an answer leaves something open.'}
          </Typography>
          <TextField label="Additional instructions (optional)" value={instructions} onChange={(e) => setInstructions(e.target.value)}
            multiline minRows={3} fullWidth slotProps={{ htmlInput: { maxLength: 5000 } }} />
          {run.error && <Alert severity="error" sx={{ mt: 2 }}>{errorMessage(run.error)}</Alert>}
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setOpen(false)}>Cancel</Button>
          <Button variant="contained" onClick={() => run.mutate()} disabled={run.isPending}>Start</Button>
        </DialogActions>
      </Dialog>
    </>
  );
}

function RequirementDialog({ project, requirement, onClose }: { project: Project; requirement: Requirement | null; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [type, setType] = useState(requirement?.type ?? 'FUNCTIONAL');
  const [text, setText] = useState(requirement?.text ?? '');
  const [priority, setPriority] = useState(requirement?.priority ?? 'MUST');
  const [criteria, setCriteria] = useState(requirement?.acceptanceCriteria ?? '');
  const [status, setStatus] = useState(requirement?.status ?? 'PROPOSED');
  const [note, setNote] = useState('');
  const save = useMutation({
    mutationFn: () =>
      requirement
        ? requirementsApi.edit(requirement.id, { expectedVersion: requirement.version, type, text, priority, acceptanceCriteria: criteria,
          status, changeNote: note })
        : requirementsApi.create(project.id, { type, text, priority, acceptanceCriteria: criteria, rationale: note }),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['requirements', project.id] });
      await queryClient.invalidateQueries({ queryKey: ['baselines', project.id] });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>{requirement ? `Edit ${requirement.key}` : 'New requirement'}</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <Stack direction="row" spacing={2}>
            <TextField select label="Type" value={type} onChange={(e) => setType(e.target.value)} sx={{ minWidth: 180 }}
              disabled={!!requirement}>
              {Object.entries(REQUIREMENT_TYPES).map(([k, v]) => <MenuItem key={k} value={k}>{v}</MenuItem>)}
            </TextField>
            <TextField select label="Priority" value={priority} onChange={(e) => setPriority(e.target.value)} sx={{ minWidth: 140 }}>
              {PRIORITIES.map((p) => <MenuItem key={p} value={p}>{p}</MenuItem>)}
            </TextField>
            {requirement && (
              <TextField select label="Status" value={status} onChange={(e) => setStatus(e.target.value)} sx={{ minWidth: 160 }}>
                {Object.entries(STATUS_LABELS).map(([k, v]) => <MenuItem key={k} value={k}>{v}</MenuItem>)}
              </TextField>
            )}
          </Stack>
          <TextField label="Requirement" value={text} onChange={(e) => setText(e.target.value)} multiline minRows={3} required />
          <TextField label="Acceptance criteria" value={criteria} onChange={(e) => setCriteria(e.target.value)} multiline minRows={2} />
          <TextField label={requirement ? 'Reason for the change' : 'Rationale'} value={note} onChange={(e) => setNote(e.target.value)} />
          {requirement && (
            <Typography variant="body2" color="text.secondary">
              Saving creates version {requirement.version + 1}; earlier versions are kept. A baseline waiting for approval is withdrawn
              when its content changes.
            </Typography>
          )}
          {save.error && <Alert severity="error">{errorMessage(save.error)}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" onClick={() => save.mutate()} disabled={save.isPending || !text.trim()}>Save</Button>
      </DialogActions>
    </Dialog>
  );
}

/** The version's text with what changed since the previous version marked (FR-REQ-002). */
function DiffText({ before, after }: { before: string | undefined; after: string }) {
  if (before === undefined || before === after) return <>{after}</>;
  return (
    <>
      {diffWords(before, after).map((p, i) =>
        p.kind === 'same' ? <span key={i}>{p.text}</span>
          : p.kind === 'added' ? <Box component="ins" key={i} sx={{ bgcolor: 'success.light', textDecoration: 'none' }}>{p.text}</Box>
            : <Box component="del" key={i} sx={{ bgcolor: 'error.light' }}>{p.text}</Box>)}
    </>
  );
}

function VersionsDialog({ requirement, onClose }: { requirement: Requirement; onClose: () => void }) {
  const versions = useQuery({ queryKey: ['requirement-versions', requirement.id], queryFn: () => requirementsApi.versions(requirement.id) });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>{requirement.key} history</DialogTitle>
      <DialogContent>
        {versions.error && <Alert severity="error">{errorMessage(versions.error)}</Alert>}
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>Newest first. Added words are highlighted green, removed words struck through.</Typography>
        <Table size="small" aria-label="Versions">
          <TableHead>
            <TableRow><TableCell>Version</TableCell><TableCell>Status</TableCell><TableCell>Text</TableCell><TableCell>Change</TableCell>
              <TableCell>When</TableCell></TableRow>
          </TableHead>
          <TableBody>
            {[...(versions.data ?? [])].sort((x, y) => y.version - x.version).map((v, _, all) => (
              <TableRow key={v.version}>
                <TableCell>v{v.version}</TableCell>
                <TableCell>{STATUS_LABELS[v.status] ?? v.status} · {v.priority}</TableCell>
                <TableCell sx={{ whiteSpace: 'pre-wrap' }}>
                  <DiffText before={all.find((p) => p.version === v.version - 1)?.text} after={v.text} />
                </TableCell>
                <TableCell>{v.changeNote || (v.agentSessionId ? 'Proposed by the Analyst' : '')}</TableCell>
                <TableCell>{new Date(v.createdAt).toLocaleString()}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </DialogContent>
      <DialogActions><Button onClick={onClose}>Close</Button></DialogActions>
    </Dialog>
  );
}

function RequirementsTab({ project }: { project: Project }) {
  const canEdit = project.allowedOperations.includes('REQUIREMENT_EDIT');
  const list = useQuery({ queryKey: ['requirements', project.id], queryFn: () => requirementsApi.list(project.id) });
  const [editing, setEditing] = useState<Requirement | null | undefined>(undefined);
  const [history, setHistory] = useState<Requirement | null>(null);
  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={2} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
        <AnalysisButton project={project} mode="EXTRACT" label="Run requirements analysis" />
        <GatedButton project={project} op="REQUIREMENT_EDIT" variant="outlined" onClick={() => setEditing(null)}>Add requirement</GatedButton>
      </Stack>
      {list.error && <Alert severity="error">{errorMessage(list.error)}</Alert>}
      {list.data?.length === 0 && (
        <Typography color="text.secondary">No requirements yet. Upload documents, then run the analysis or add requirements yourself.</Typography>
      )}
      {!!list.data?.length && (
        <Table size="small" aria-label="Requirements">
          <TableHead>
            <TableRow><TableCell>Key</TableCell><TableCell>Requirement</TableCell><TableCell>Priority</TableCell><TableCell>Status</TableCell>
              <TableCell>Sources</TableCell><TableCell /></TableRow>
          </TableHead>
          <TableBody>
            {list.data.map((r) => (
              <TableRow key={r.id}>
                <TableCell sx={{ whiteSpace: 'nowrap' }}>{r.key}<Typography variant="caption" sx={{ display: "block" }}>v{r.version}</Typography></TableCell>
                <TableCell sx={{ whiteSpace: 'pre-wrap' }}>
                  {r.text}
                  {r.acceptanceCriteria && (
                    <Typography variant="body2" color="text.secondary">Acceptance: {r.acceptanceCriteria}</Typography>
                  )}
                </TableCell>
                <TableCell>{r.priority}</TableCell>
                <TableCell><Chip size="small" label={STATUS_LABELS[r.status] ?? r.status} /></TableCell>
                <TableCell>
                  {r.sourceRefs.map((s, i) => <Typography key={i} variant="body2">{sourceLabel(s)}</Typography>)}
                  {r.agentSessionId && <Typography variant="caption" color="text.secondary">Proposed by the Analyst</Typography>}
                </TableCell>
                <TableCell sx={{ whiteSpace: 'nowrap' }}>
                  <Button size="small" onClick={() => setHistory(r)}>History</Button>
                  {canEdit && <Button size="small" onClick={() => setEditing(r)}>Edit</Button>}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {editing !== undefined && <RequirementDialog project={project} requirement={editing} onClose={() => setEditing(undefined)} />}
      {history && <VersionsDialog requirement={history} onClose={() => setHistory(null)} />}
    </Stack>
  );
}

function BaselineDetailDialog({ baseline, canExport, onClose }: { baseline: Baseline; canExport: boolean; onClose: () => void }) {
  const detail = useQuery({ queryKey: ['baseline', baseline.id], queryFn: () => requirementsApi.baseline(baseline.id) });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>Baseline {baseline.baselineNo}</DialogTitle>
      <DialogContent>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>Content hash {baseline.contentHash}</Typography>
        {canExport && (
          <Stack direction="row" spacing={2} sx={{ mb: 2 }}>
            <Link href={requirementsApi.exportUrl(baseline.id, 'xlsx')}>Excel</Link>
            <Link href={requirementsApi.exportUrl(baseline.id, 'csv')}>CSV</Link>
            <Link href={requirementsApi.exportUrl(baseline.id, 'md')}>Markdown</Link>
          </Stack>
        )}
        {detail.error && <Alert severity="error">{errorMessage(detail.error)}</Alert>}
        <Table size="small" aria-label="Baseline requirements">
          <TableHead><TableRow><TableCell>Key</TableCell><TableCell>Requirement</TableCell><TableCell>Priority</TableCell>
            <TableCell>Version</TableCell></TableRow></TableHead>
          <TableBody>
            {(detail.data?.requirements ?? []).map((r) => (
              <TableRow key={r.key}><TableCell>{r.key}</TableCell><TableCell sx={{ whiteSpace: 'pre-wrap' }}>{r.text}</TableCell>
                <TableCell>{r.priority}</TableCell><TableCell>v{r.version}</TableCell></TableRow>
            ))}
          </TableBody>
        </Table>
      </DialogContent>
      <DialogActions><Button onClick={onClose}>Close</Button></DialogActions>
    </Dialog>
  );
}

function ChangeRequestDialog({ project, onClose }: { project: Project; onClose: () => void }) {
  const queryClient = useQueryClient();
  const reqs = useQuery({ queryKey: ['requirements', project.id], queryFn: () => requirementsApi.list(project.id) });
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [changes, setChanges] = useState<Change[]>([{ action: 'MODIFY', reqKey: '', text: '' }]);
  const save = useMutation({
    mutationFn: () => requirementsApi.createChangeRequest(project.id, title, description, changes),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['change-requests', project.id] });
      onClose();
    },
  });
  const update = (i: number, patch: Partial<Change>) => setChanges(changes.map((c, j) => (j === i ? { ...c, ...patch } : c)));
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>New change request</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <TextField label="Title" value={title} onChange={(e) => setTitle(e.target.value)} required />
          <TextField label="Why is the change needed?" value={description} onChange={(e) => setDescription(e.target.value)} multiline minRows={2} />
          {changes.map((c, i) => (
            <Paper key={i} variant="outlined" sx={{ p: 2 }}>
              <Stack spacing={2}>
                <Stack direction="row" spacing={2}>
                  <TextField select label="Change" value={c.action} sx={{ minWidth: 140 }}
                    onChange={(e) => {
                      const action = e.target.value as Change['action'];
                      // A new requirement needs a type and a priority; start from the defaults the selects show.
                      update(i, action === 'ADD' ? { action, type: c.type ?? 'FUNCTIONAL', priority: c.priority ?? 'MUST' } : { action });
                    }}>
                    <MenuItem value="ADD">Add</MenuItem><MenuItem value="MODIFY">Modify</MenuItem><MenuItem value="WITHDRAW">Withdraw</MenuItem>
                  </TextField>
                  {c.action === 'ADD' ? (
                    <>
                      <TextField select label="Type" value={c.type ?? 'FUNCTIONAL'} sx={{ minWidth: 160 }} onChange={(e) => update(i, { type: e.target.value })}>
                        {Object.entries(REQUIREMENT_TYPES).map(([k, v]) => <MenuItem key={k} value={k}>{v}</MenuItem>)}
                      </TextField>
                      <TextField select label="Priority" value={c.priority ?? 'MUST'} sx={{ minWidth: 120 }} onChange={(e) => update(i, { priority: e.target.value })}>
                        {PRIORITIES.map((p) => <MenuItem key={p} value={p}>{p}</MenuItem>)}
                      </TextField>
                    </>
                  ) : (
                    <TextField select label="Requirement" value={c.reqKey ?? ''} sx={{ minWidth: 160 }} onChange={(e) => update(i, { reqKey: e.target.value })}>
                      {(reqs.data ?? []).map((r) => <MenuItem key={r.key} value={r.key}>{r.key}</MenuItem>)}
                    </TextField>
                  )}
                </Stack>
                {c.action !== 'WITHDRAW' && (
                  <TextField label={c.action === 'ADD' ? 'Requirement' : 'New text (leave empty to keep)'} value={c.text ?? ''} multiline
                    onChange={(e) => update(i, { text: e.target.value })} />
                )}
              </Stack>
            </Paper>
          ))}
          <Box>
            <Button onClick={() => setChanges([...changes, { action: 'ADD', type: 'FUNCTIONAL', priority: 'MUST', text: '' }])}>
              Add another change
            </Button>
          </Box>
          <Typography variant="body2" color="text.secondary">
            The change request goes to the Owner for approval. When it is approved, the changes are applied and the next baseline is created.
          </Typography>
          {save.error && <Alert severity="error">{errorMessage(save.error)}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" onClick={() => save.mutate()} disabled={save.isPending || !title.trim()}>Submit for approval</Button>
      </DialogActions>
    </Dialog>
  );
}

function BaselinesTab({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const ops = new Set(project.allowedOperations);
  const baselines = useQuery({ queryKey: ['baselines', project.id], queryFn: () => requirementsApi.baselines(project.id) });
  const crs = useQuery({ queryKey: ['change-requests', project.id], queryFn: () => requirementsApi.changeRequests(project.id) });
  const [summary, setSummary] = useState('');
  const [open, setOpen] = useState<Baseline | null>(null);
  const [crOpen, setCrOpen] = useState(false);
  const draft = useMutation({
    mutationFn: () => requirementsApi.draftBaseline(project.id, summary),
    onSuccess: async () => {
      setSummary('');
      await queryClient.invalidateQueries({ queryKey: ['baselines', project.id] });
      await queryClient.invalidateQueries({ queryKey: ['project', project.id] });
    },
  });
  const hasApproved = baselines.data?.some((b) => b.status === 'APPROVED');
  return (
    <Stack spacing={3}>
      {ops.has('REQUIREMENT_EDIT') && ['ANALYSIS', 'CLARIFICATION'].includes(project.state) && (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h6" component="h3" gutterBottom>Draft a baseline</Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
            A baseline freezes the confirmed and proposed requirements and the registers. It needs every mandatory question answered and is
            sent to the Owner for approval.
          </Typography>
          <Stack direction="row" spacing={2}>
            <TextField label="Summary" value={summary} onChange={(e) => setSummary(e.target.value)} fullWidth size="small" />
            <Button variant="contained" onClick={() => draft.mutate()} disabled={draft.isPending}>Create draft</Button>
          </Stack>
          {draft.error && <Alert severity="error" sx={{ mt: 2 }}>{errorMessage(draft.error)}</Alert>}
        </Paper>
      )}
      {baselines.error && <Alert severity="error">{errorMessage(baselines.error)}</Alert>}
      <Table size="small" aria-label="Baselines">
        <TableHead><TableRow><TableCell>Baseline</TableCell><TableCell>Status</TableCell><TableCell>Requirements</TableCell>
          <TableCell>Summary</TableCell><TableCell>Created</TableCell><TableCell /></TableRow></TableHead>
        <TableBody>
          {(baselines.data ?? []).map((b) => {
            const s = BASELINE_LABELS[b.status] ?? { label: b.status, color: 'default' as const };
            return (
              <TableRow key={b.id}>
                <TableCell>Baseline {b.baselineNo}</TableCell>
                <TableCell><Chip size="small" label={s.label} color={s.color} /></TableCell>
                <TableCell>{b.items}</TableCell>
                <TableCell>{b.summary}</TableCell>
                <TableCell>{new Date(b.createdAt).toLocaleString()}</TableCell>
                <TableCell sx={{ whiteSpace: 'nowrap' }}>
                  <Button size="small" onClick={() => setOpen(b)}>Open</Button>
                  {b.status === 'PENDING_APPROVAL' && (
                    <Button size="small" component={RouterLink} to={`/projects/${project.id}/approvals`}>Approvals</Button>
                  )}
                </TableCell>
              </TableRow>
            );
          })}
          {baselines.data?.length === 0 && <TableRow><TableCell colSpan={6}>No baselines yet.</TableCell></TableRow>}
        </TableBody>
      </Table>
      <Box>
        <Stack direction="row" spacing={2} sx={{ alignItems: 'center', mb: 1 }}>
          <Typography variant="h6" component="h3">Change requests</Typography>
          {ops.has('CHANGE_REQUEST_CREATE') && hasApproved && <Button variant="outlined" onClick={() => setCrOpen(true)}>New change request</Button>}
        </Stack>
        {crs.error && <Alert severity="error">{errorMessage(crs.error)}</Alert>}
        <Table size="small" aria-label="Change requests">
          <TableHead><TableRow><TableCell>Key</TableCell><TableCell>Title</TableCell><TableCell>Status</TableCell><TableCell>Baseline</TableCell></TableRow></TableHead>
          <TableBody>
            {(crs.data ?? []).map((c) => (
              <TableRow key={c.id}>
                <TableCell>{c.crKey}</TableCell><TableCell>{c.title}</TableCell>
                <TableCell><Chip size="small" label={BASELINE_LABELS[c.status]?.label ?? c.status} color={BASELINE_LABELS[c.status]?.color ?? 'default'} /></TableCell>
                <TableCell>{c.baselineTo ? `${c.baselineFrom} → ${c.baselineTo}` : `from ${c.baselineFrom}`}</TableCell>
              </TableRow>
            ))}
            {crs.data?.length === 0 && <TableRow><TableCell colSpan={4}>No change requests.</TableCell></TableRow>}
          </TableBody>
        </Table>
      </Box>
      {open && <BaselineDetailDialog baseline={open} canExport={ops.has('BASELINE_EXPORT')} onClose={() => setOpen(null)} />}
      {crOpen && <ChangeRequestDialog project={project} onClose={() => setCrOpen(false)} />}
    </Stack>
  );
}

/** Requirements: the list with versions and sources, Analyst runs, baselines, exports and change requests (FR-REQ-*). */
export function RequirementsSection({ project }: { project: Project }) {
  const [tab, setTab] = useState(0);
  return (
    <Paper variant="outlined" sx={{ p: 3 }}>
      <Typography variant="h5" component="h2" gutterBottom>Requirements</Typography>
      <Tabs value={tab} onChange={(_, v: number) => setTab(v)} sx={{ mb: 2 }}>
        <Tab label="Requirements" />
        <Tab label="Baselines and changes" />
      </Tabs>
      {tab === 0 ? <RequirementsTab project={project} /> : <BaselinesTab project={project} />}
    </Paper>
  );
}
