import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  FormGroup,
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
import { useState } from 'react';
import { projectsApi, type Project } from '../../api/projects';
import { SCAN_TOOLS, securityApi, TARGET_TYPES, type Available, type Scope } from '../../api/security';
import { errorMessage } from '../auth/AuthCard';
import { GatedButton } from './Unavailable';

const SEVERITY_COLOR: Record<string, 'error' | 'warning' | 'info' | 'default'> = {
  CRITICAL: 'error', HIGH: 'error', MEDIUM: 'warning', LOW: 'info', INFORMATIONAL: 'default',
};
const lower = (s: string) => s.replaceAll('_', ' ').toLowerCase();
const STATUS_TEXT: Record<string, string> = {
  NEW: 'New', ASSIGNED: 'Assigned', IN_PROGRESS: 'In progress', FIXED: 'Fixed', RETEST: 'Ready for verification', CLOSED: 'Closed',
  REOPENED: 'Reopened', REJECTED: 'Rejected', DEFERRED: 'Deferred', ACCEPTED_RISK: 'Risk accepted',
};

/**
 * Security testing (FR-SCN-001..008): the confirmed scope and drafts, scans of the scope's targets,
 * findings from the tools' reports (AI review findings marked until confirmed), and the assessment
 * report. Every rule is enforced by the server; the controls shown follow the user's rights.
 */
export function SecuritySection({ project }: { project: Project }) {
  const ops = project.allowedOperations;
  const canScan = ops.includes('SCAN_SANDBOX_TARGET');
  const scopes = useQuery({ queryKey: ['security-scopes', project.id], queryFn: () => securityApi.scopes(project.id) });
  const confirmed = scopes.data?.find((s) => s.status === 'CONFIRMED');
  const drafts = scopes.data?.filter((s) => s.status === 'DRAFT') ?? [];
  const [proposing, setProposing] = useState(false);

  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 1 }}>
          <Typography variant="h5" component="h2">Security test scope</Typography>
          <GatedButton project={project} op="SCAN_SANDBOX_TARGET" onClick={() => setProposing(true)}>Propose a scope</GatedButton>
        </Stack>
        {scopes.error && <Alert severity="error">{errorMessage(scopes.error)}</Alert>}
        {scopes.data && !confirmed && (
          <Alert severity="info">No confirmed scope: no scan can run until a person holding Security Tester confirms one.</Alert>
        )}
        {confirmed && <ScopeCard scope={confirmed} />}
        {drafts.map((d) => <ScopeCard key={d.id} scope={d} project={project} canConfirm={canScan} />)}
      </Paper>
      {confirmed && <ScansPanel project={project} scope={confirmed} canScan={canScan} />}
      <FindingsPanel project={project} />
      <ReportPanel project={project} />
      {proposing && <ProposeScopeDialog project={project} onClose={() => setProposing(false)} />}
    </Stack>
  );
}

function ScopeCard({ scope, project, canConfirm }: { scope: Scope; project?: Project; canConfirm?: boolean }) {
  const queryClient = useQueryClient();
  const confirm = useMutation({
    mutationFn: () => securityApi.confirm(scope.id),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['security-scopes', project?.id] }),
  });
  return (
    <Box role="group" aria-label={`Scope version ${scope.version}`} sx={{ border: 1, borderColor: 'divider', borderRadius: 1, p: 1.5, mt: 1 }}>
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
        <Typography><strong>Version {scope.version}</strong></Typography>
        <Chip size="small" color={scope.status === 'CONFIRMED' ? 'success' : 'default'} label={lower(scope.status)} />
        {scope.status === 'CONFIRMED' && !scope.active && <Chip size="small" color="warning" label="outside its window" />}
        {scope.agentSessionId && <Chip size="small" variant="outlined" label="proposed by an agent" />}
      </Stack>
      <Typography variant="body2">
        {new Date(scope.windowStart).toLocaleString()} – {new Date(scope.windowEnd).toLocaleString()} · tools: {scope.tools.map(lower).join(', ')}
      </Typography>
      <Typography variant="body2">Targets: {scope.targets.map((t) => t.label + (t.authenticated ? ' (authenticated)' : '')).join('; ')}</Typography>
      <Typography variant="body2" color="text.secondary">Authorization: {scope.authorizationStatement}</Typography>
      {confirm.error && <Alert severity="error">{errorMessage(confirm.error)}</Alert>}
      {canConfirm && scope.status === 'DRAFT' && (
        <Button size="small" variant="contained" sx={{ mt: 1 }} onClick={() => confirm.mutate()} disabled={confirm.isPending}>
          Confirm this scope
        </Button>
      )}
    </Box>
  );
}

function ProposeScopeDialog({ project, onClose }: { project: Project; onClose: () => void }) {
  const queryClient = useQueryClient();
  const now = new Date();
  const local = (d: Date) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
  const [targets, setTargets] = useState([{ type: 'SOURCE', ref: '', authHeaderName: '', authHeaderValue: '' }]);
  const [tools, setTools] = useState<string[]>(['TRIVY_SECRET', 'TRIVY_CONFIG']);
  const [start, setStart] = useState(local(now));
  const [end, setEnd] = useState(local(new Date(now.getTime() + 7 * 86400000)));
  const [statement, setStatement] = useState('');
  const propose = useMutation({
    mutationFn: () => securityApi.propose(project.id, {
      targets: targets.map((t) => ({ type: t.type, ref: t.ref, authHeaderName: t.authHeaderName || undefined,
        authHeaderValue: t.authHeaderValue || undefined })),
      tools, windowStart: new Date(start).toISOString(), windowEnd: new Date(end).toISOString(), authorizationStatement: statement,
    }),
    onSuccess: () => { queryClient.invalidateQueries({ queryKey: ['security-scopes', project.id] }); onClose(); },
  });
  const set = (i: number, k: string, v: string) => setTargets(targets.map((t, j) => (j === i ? { ...t, [k]: v } : t)));
  return (
    <Dialog open onClose={onClose} maxWidth="md" fullWidth aria-labelledby="scope-title">
      <DialogTitle id="scope-title">Propose a security test scope</DialogTitle>
      <DialogContent>
        <Stack spacing={1.5} sx={{ mt: 1 }}>
          <Typography variant="body2" color="text.secondary">
            Targets are the project&apos;s own sandbox targets. A person holding Security Tester confirms the scope before any scan.
          </Typography>
          {propose.error && <Alert severity="error">{errorMessage(propose.error)}</Alert>}
          {targets.map((t, i) => (
            <Stack key={i} direction={{ xs: 'column', sm: 'row' }} spacing={1}>
              <TextField select size="small" label="Target type" value={t.type} onChange={(e) => set(i, 'type', e.target.value)} sx={{ minWidth: 190 }}>
                {TARGET_TYPES.map((x) => <MenuItem key={x} value={x}>{lower(x)}</MenuItem>)}
              </TextField>
              {t.type !== 'SOURCE' && (
                <TextField size="small" label={t.type === 'TEST_ENVIRONMENT' ? 'Environment asset' : t.type === 'IMAGE' ? 'Image name' : 'Project key'}
                  value={t.ref} onChange={(e) => set(i, 'ref', e.target.value)} />
              )}
              {t.type === 'TEST_ENVIRONMENT' && (
                <>
                  <TextField size="small" label="Auth header (optional)" value={t.authHeaderName} onChange={(e) => set(i, 'authHeaderName', e.target.value)} />
                  <TextField size="small" type="password" label="Header value" value={t.authHeaderValue}
                    onChange={(e) => set(i, 'authHeaderValue', e.target.value)} />
                </>
              )}
            </Stack>
          ))}
          <Box><Button size="small" onClick={() => setTargets([...targets, { type: 'TEST_ENVIRONMENT', ref: '', authHeaderName: '', authHeaderValue: '' }])}>
            Add a target</Button></Box>
          <FormGroup row aria-label="Tools">
            {SCAN_TOOLS.map((tool) => (
              <FormControlLabel key={tool} label={lower(tool)} control={<Checkbox checked={tools.includes(tool)}
                onChange={(e) => setTools(e.target.checked ? [...tools, tool] : tools.filter((x) => x !== tool))} />} />
            ))}
          </FormGroup>
          <Stack direction="row" spacing={1}>
            <TextField size="small" type="datetime-local" label="From" value={start} onChange={(e) => setStart(e.target.value)}
              slotProps={{ inputLabel: { shrink: true } }} />
            <TextField size="small" type="datetime-local" label="Until" value={end} onChange={(e) => setEnd(e.target.value)}
              slotProps={{ inputLabel: { shrink: true } }} />
          </Stack>
          <TextField label="Authorization statement" multiline minRows={2} value={statement} onChange={(e) => setStatement(e.target.value)}
            helperText="Who authorizes these tests, on what, and when" />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" onClick={() => propose.mutate()} disabled={propose.isPending}>Propose</Button>
      </DialogActions>
    </Dialog>
  );
}

function ScansPanel({ project, scope, canScan }: { project: Project; scope: Scope; canScan: boolean }) {
  const queryClient = useQueryClient();
  const scans = useQuery({
    queryKey: ['security-scans', project.id], queryFn: () => securityApi.scans(project.id),
    refetchInterval: (q) => (q.state.data?.some((s) => s.status === 'RUNNING') ? 3000 : false),
  });
  const [tool, setTool] = useState<string>(scope.tools[0] ?? '');
  const [target, setTarget] = useState('');
  const start = useMutation({
    mutationFn: () => securityApi.scan(project.id, tool, target),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['security-scans', project.id] });
      queryClient.invalidateQueries({ queryKey: ['security-findings', project.id] });
    },
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h5" component="h2" gutterBottom>Scans</Typography>
      {canScan && (
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mb: 2 }}>
          <TextField select size="small" label="Tool" value={tool} onChange={(e) => setTool(e.target.value)} sx={{ minWidth: 200 }}>
            {scope.tools.map((t) => <MenuItem key={t} value={t}>{lower(t)}</MenuItem>)}
          </TextField>
          <TextField select size="small" label="Target" value={target} onChange={(e) => setTarget(e.target.value)} sx={{ minWidth: 260 }}>
            <MenuItem value="">The only matching target</MenuItem>
            {scope.targets.map((t) => <MenuItem key={t.type + t.ref} value={t.ref}>{t.label}</MenuItem>)}
          </TextField>
          <Button variant="contained" onClick={() => start.mutate()} disabled={!tool || start.isPending}>Run scan</Button>
        </Stack>
      )}
      {start.error && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(start.error)}</Alert>}
      {start.data && <Alert severity="info" sx={{ mb: 1 }}>{start.data.message}</Alert>}
      {scans.data && scans.data.length === 0 && <Typography color="text.secondary">No scans yet.</Typography>}
      {scans.data && scans.data.length > 0 && (
        <Table size="small" aria-label="Scans">
          <TableHead><TableRow><TableCell>Started</TableCell><TableCell>Tool</TableCell><TableCell>Target</TableCell>
            <TableCell>Status</TableCell><TableCell>Result</TableCell></TableRow></TableHead>
          <TableBody>
            {scans.data.map((s) => (
              <TableRow key={s.id}>
                <TableCell>{new Date(s.createdAt).toLocaleString()}</TableCell>
                <TableCell>{lower(s.tool)}</TableCell>
                <TableCell>{s.targetLabel}</TableCell>
                <TableCell>{s.status === 'NOT_RUN' ? 'not run' : lower(s.status)}</TableCell>
                <TableCell>
                  {s.status === 'INGESTED' && `${String(s.summary?.findings ?? 0)} findings`}
                  {s.status === 'NOT_RUN' && String(s.summary?.reason ?? '')}
                  {s.sandboxRunId && <> · <Link href={`/api/v1/runs/${s.sandboxRunId}/log`}>log</Link></>}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </Paper>
  );
}

function FindingsPanel({ project }: { project: Project }) {
  const [status, setStatus] = useState('');
  const query = status ? `status=${status}` : '';
  const findings = useQuery({ queryKey: ['security-findings', project.id, query], queryFn: () => securityApi.findings(project.id, query),
    refetchOnMount: 'always' });
  const [selected, setSelected] = useState<string | null>(null);
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 1 }}>
        <Typography variant="h5" component="h2">Findings</Typography>
        <TextField select size="small" label="Status" value={status} onChange={(e) => setStatus(e.target.value)} sx={{ minWidth: 180 }}>
          <MenuItem value="">All</MenuItem>
          {Object.keys(STATUS_TEXT).map((s) => <MenuItem key={s} value={s}>{STATUS_TEXT[s]}</MenuItem>)}
        </TextField>
      </Stack>
      {findings.data && findings.data.length === 0 && <Typography color="text.secondary">No findings.</Typography>}
      {findings.data && findings.data.length > 0 && (
        <Table size="small" aria-label="Findings">
          <TableHead><TableRow><TableCell>Finding</TableCell><TableCell>Title</TableCell><TableCell>Severity</TableCell>
            <TableCell>Status</TableCell><TableCell>Source</TableCell></TableRow></TableHead>
          <TableBody>
            {findings.data.map((f) => (
              <TableRow key={f.id} hover sx={{ cursor: 'pointer' }} onClick={() => setSelected(f.id)}>
                <TableCell>{f.key}</TableCell>
                <TableCell>{f.title}</TableCell>
                <TableCell><Chip size="small" color={SEVERITY_COLOR[f.severity] ?? 'default'} label={lower(f.severity)} /></TableCell>
                <TableCell>{STATUS_TEXT[f.status] ?? f.status}</TableCell>
                <TableCell>
                  {f.confirmation === 'AI_REVIEW' ? <Chip size="small" color="warning" label="AI review · unconfirmed" />
                    : `${lower(f.tool)}${f.confirmation === 'CONFIRMED' ? ' · confirmed' : ''}`}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {selected && <FindingDialog project={project} findingId={selected} onClose={() => setSelected(null)} />}
    </Paper>
  );
}

function FindingDialog({ project, findingId, onClose }: { project: Project; findingId: string; onClose: () => void }) {
  const queryClient = useQueryClient();
  const detail = useQuery({ queryKey: ['security-finding', findingId], queryFn: () => securityApi.finding(findingId) });
  const members = useQuery({ queryKey: ['members', project.id], queryFn: () => projectsApi.members(project.id) });
  const scans = useQuery({ queryKey: ['security-scans', project.id], queryFn: () => securityApi.scans(project.id) });
  const [action, setAction] = useState<Available | null>(null);
  const [form, setForm] = useState<Record<string, string>>({});
  const [evidence, setEvidence] = useState('');
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['security-finding', findingId] });
    queryClient.invalidateQueries({ queryKey: ['security-findings', project.id] });
  };
  const transition = useMutation({
    mutationFn: (a: Available) => securityApi.transition(findingId, { to: a.to, ...form }),
    onSuccess: () => { setAction(null); setForm({}); refresh(); },
  });
  const confirm = useMutation({
    mutationFn: () => securityApi.confirmFinding(findingId, evidence.match(/^SF-\d+$/i) ? { toolFinding: evidence } : { reproduction: evidence }),
    onSuccess: refresh,
  });
  const decide = useMutation({ mutationFn: (approve: boolean) => securityApi.decide(findingId, approve, form.decision ?? ''), onSuccess: refresh });
  const defect = useMutation({ mutationFn: () => securityApi.raiseDefect(findingId), onSuccess: refresh });
  const ops = project.allowedOperations;
  if (!detail.data) {
    return <Dialog open onClose={onClose}><DialogContent>{detail.error ? <Alert severity="error">{errorMessage(detail.error)}</Alert>
      : <Typography>Loading…</Typography>}</DialogContent></Dialog>;
  }
  const { finding: f, history, requests, available } = detail.data;
  const pending = requests.find((r) => r.status === 'PENDING');
  const nameOf = (id: string | null) => members.data?.find((m) => m.userId === id)?.displayName ?? (id ? 'a former member' : '—');
  const field = (k: string, label: string) => (
    <TextField size="small" label={label} value={form[k] ?? ''} onChange={(e) => setForm({ ...form, [k]: e.target.value })} />
  );
  return (
    <Dialog open onClose={onClose} maxWidth="md" fullWidth aria-labelledby="finding-title">
      <DialogTitle id="finding-title">{f.key} — {f.title}</DialogTitle>
      <DialogContent>
        <Stack spacing={1.5}>
          <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
            <Chip size="small" color={SEVERITY_COLOR[f.severity] ?? 'default'} label={lower(f.severity)} />
            <Chip size="small" label={STATUS_TEXT[f.status] ?? f.status} />
            <Chip size="small" variant="outlined" label={`${lower(f.tool)} · ${f.ruleId}`} />
            {f.cwe && <Chip size="small" variant="outlined" label={`CWE-${f.cwe}`} />}
            {f.confirmation === 'AI_REVIEW' && <Chip size="small" color="warning" label="AI review · needs confirmation evidence" />}
          </Stack>
          <Typography sx={{ whiteSpace: 'pre-wrap' }}>{f.description}</Typography>
          <Typography variant="body2" sx={{ fontFamily: 'monospace' }}>{JSON.stringify(f.location)}</Typography>
          {f.confirmation === 'AI_REVIEW' && ops.includes('SECURITY_REVIEW') && (
            <Stack direction="row" spacing={1}>
              <TextField size="small" label="Evidence: a tool finding key, or how you reproduced it" value={evidence}
                onChange={(e) => setEvidence(e.target.value)} sx={{ flexGrow: 1 }} />
              <Button onClick={() => confirm.mutate()} disabled={!evidence || confirm.isPending}>Confirm</Button>
            </Stack>
          )}
          {confirm.error && <Alert severity="error">{errorMessage(confirm.error)}</Alert>}
          {pending && (
            <Alert severity="info">
              A Security Tester asked the Owner to mark this finding {lower(pending.targetStatus)}: {pending.justification}
              {ops.includes('DEFECT_OWNER_DECIDE') && (
                <Stack direction="row" spacing={1} sx={{ mt: 1 }}>
                  {field('decision', 'Decision comment')}
                  <Button variant="contained" onClick={() => decide.mutate(true)}>Approve</Button>
                  <Button color="error" onClick={() => decide.mutate(false)}>Reject</Button>
                </Stack>
              )}
            </Alert>
          )}
          {available.length > 0 && (
            <Box>
              <Typography variant="h6" component="h3">Next steps</Typography>
              <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
                {available.map((a) => (
                  <Button key={a.to} variant={action?.to === a.to ? 'contained' : 'outlined'} onClick={() => { setAction(a); setForm({}); }}>
                    {a.request ? `Ask the Owner: ${STATUS_TEXT[a.to]}` : STATUS_TEXT[a.to]}
                  </Button>
                ))}
              </Stack>
              {action && (
                <Box component="form" aria-label={`Move to ${STATUS_TEXT[action.to]}`} sx={{ mt: 1 }}
                  onSubmit={(e) => { e.preventDefault(); transition.mutate(action); }}>
                  {transition.error && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(transition.error)}</Alert>}
                  <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
                    {action.needs === 'ASSIGNEE' && (
                      <TextField select size="small" label="Assignee" value={form.assigneeId ?? ''} sx={{ minWidth: 200 }}
                        onChange={(e) => setForm({ ...form, assigneeId: e.target.value })}>
                        {(members.data ?? []).filter((m) => m.active && m.role !== 'VIEWER').map((m) => (
                          <MenuItem key={m.userId} value={m.userId}>{m.displayName} ({m.username})</MenuItem>
                        ))}
                      </TextField>
                    )}
                    {action.needs === 'FIX_COMMIT' && field('fixCommit', 'Fix commit')}
                    {(action.needs === 'PASSING_RETEST' || action.needs === 'FAILING_RETEST') && (
                      <TextField select size="small" label="Verification scan" value={form.scanId ?? ''} sx={{ minWidth: 280 }}
                        onChange={(e) => setForm({ ...form, scanId: e.target.value })}>
                        {(scans.data ?? []).filter((s) => s.status === 'INGESTED' && s.tool === f.tool).map((s) => (
                          <MenuItem key={s.id} value={s.id}>{lower(s.tool)} · {new Date(s.createdAt).toLocaleString()}</MenuItem>
                        ))}
                      </TextField>
                    )}
                    {field('comment', action.needs === 'JUSTIFICATION' ? 'Justification' : 'Comment')}
                    <Button type="submit" variant="contained" disabled={transition.isPending}>{action.request ? 'Send to the Owner' : 'Confirm'}</Button>
                  </Stack>
                </Box>
              )}
            </Box>
          )}
          {f.confirmation !== 'AI_REVIEW' && ops.includes('DEFECT_RAISE') && (
            <Box>
              <Button size="small" onClick={() => defect.mutate()} disabled={defect.isPending}>Raise a defect for this finding</Button>
              {defect.data && <Typography component="span" sx={{ ml: 1 }}>Raised {defect.data.defectKey}.</Typography>}
              {defect.error && <Typography component="span" color="error" sx={{ ml: 1 }}>{errorMessage(defect.error)}</Typography>}
            </Box>
          )}
          <Typography variant="h6" component="h3">History</Typography>
          <Table size="small" aria-label="History">
            <TableBody>
              {history.map((h) => (
                <TableRow key={h.id}>
                  <TableCell>{new Date(h.at).toLocaleString()}</TableCell>
                  <TableCell>{h.fromStatus && h.fromStatus !== h.toStatus ? `${STATUS_TEXT[h.fromStatus]} → ` : ''}{STATUS_TEXT[h.toStatus]}</TableCell>
                  <TableCell>{h.actorKind === 'SYSTEM' ? 'Platform' : h.actorKind === 'AGENT'
                    ? `${lower(h.agentRole ?? '')} agent for ${nameOf(h.actorId)}` : nameOf(h.actorId)}</TableCell>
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

function ReportPanel({ project }: { project: Project }) {
  const report = useQuery({ queryKey: ['security-report', project.id], queryFn: () => securityApi.report(project.id) });
  if (!report.data) return null;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 1 }}>
        <Typography variant="h5" component="h2">Security assessment</Typography>
        <Link href={securityApi.reportUrl(project.id)}>Download report (Markdown)</Link>
      </Stack>
      {report.data.blockingRelease.length > 0
        ? <Alert severity="error">Open confirmed Critical or High findings block the release: {report.data.blockingRelease.join(', ')}.</Alert>
        : <Alert severity="success">No open confirmed Critical or High findings.</Alert>}
      <Table size="small" aria-label="Tools" sx={{ mt: 1 }}>
        <TableHead><TableRow><TableCell>Tool</TableCell><TableCell>In scope</TableCell><TableCell>Status</TableCell><TableCell>Detail</TableCell></TableRow></TableHead>
        <TableBody>
          {report.data.tools.map((t) => (
            <TableRow key={t.tool}>
              <TableCell>{lower(t.tool)}</TableCell>
              <TableCell>{t.inScope ? 'yes' : 'no'}</TableCell>
              <TableCell>{t.status === 'RAN' ? 'ran' : 'not run'}</TableCell>
              <TableCell>{t.status === 'RAN' ? `${t.findings ?? 0} findings on ${t.target ?? ''}` : t.reason}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Paper>
  );
}

