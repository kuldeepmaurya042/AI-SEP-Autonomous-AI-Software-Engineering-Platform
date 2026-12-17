import {
  Alert,
  Box,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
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
import type { Project } from '../../api/projects';
import { LABEL_TEXT, testingApi, type ExecStatus, type TestCase, type TestExecution } from '../../api/testing';
import { errorMessage } from '../auth/AuthCard';
import { RaiseDefectDialog } from './DefectsSection';
import { UnavailableNote } from './Unavailable';

const STATUS_COLOR: Record<string, 'success' | 'error' | 'warning' | 'default' | 'info'> = {
  PASS: 'success', FAIL: 'error', BLOCKED: 'warning', NOT_RUN: 'default', PARTIAL: 'info', NO_CASES: 'default',
};

function StatusChip({ status, label }: { status: string | null | undefined; label?: string | null }) {
  if (!status) return <Typography variant="body2" color="text.secondary">—</Typography>;
  return (
    <Chip size="small" color={STATUS_COLOR[status] ?? 'default'}
      label={`${status.replace('_', ' ').toLowerCase()}${label ? ` · ${LABEL_TEXT[label as keyof typeof LABEL_TEXT] ?? label}` : ''}`} />
  );
}

/**
 * Test management (FR-TST): cases with their latest results, suites and their runs, coverage of the
 * baseline, the test report and the test-assets area. Results come from run reports or from a
 * person holding TESTER; AI heuristic reviews are shown apart and never as pass or fail.
 */
export function TestingSection({ project }: { project: Project }) {
  const [tab, setTab] = useState(0);
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h5" component="h2" gutterBottom>Testing</Typography>
      <Tabs value={tab} onChange={(_, v: number) => setTab(v)} aria-label="Testing views" sx={{ mb: 2 }}>
        <Tab label="Cases" />
        <Tab label="Suites and runs" />
        <Tab label="Coverage" />
        <Tab label="Report" />
        <Tab label="Test assets" />
      </Tabs>
      {tab === 0 && <CasesView project={project} />}
      {tab === 1 && <SuitesView project={project} />}
      {tab === 2 && <CoverageView project={project} />}
      {tab === 3 && <ReportView project={project} />}
      {tab === 4 && <AssetsView project={project} />}
    </Paper>
  );
}

function CasesView({ project }: { project: Project }) {
  // Results arrive in the background (suite runs), so the list is read again whenever it is shown.
  const cases = useQuery({ queryKey: ['test-cases', project.id], queryFn: () => testingApi.cases(project.id), refetchOnMount: 'always' });
  const [selected, setSelected] = useState<TestCase | null>(null);
  if (cases.isPending) return <Typography>Loading…</Typography>;
  if (cases.error) return <Alert severity="error">{errorMessage(cases.error)}</Alert>;
  if (cases.data.length === 0) {
    return <Typography color="text.secondary">No test cases yet. The Tester agent derives them from the approved baseline.</Typography>;
  }
  return (
    <>
      <Table size="small" aria-label="Test cases">
        <TableHead>
          <TableRow>
            <TableCell>Case</TableCell><TableCell>Title</TableCell><TableCell>Category</TableCell><TableCell>Mode</TableCell>
            <TableCell>Requirements</TableCell><TableCell>Latest result</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {cases.data.map((c) => (
            <TableRow key={c.id} hover onClick={() => setSelected(c)} sx={{ cursor: 'pointer', opacity: c.status === 'RETIRED' ? 0.5 : 1 }}>
              <TableCell>{c.key} <Typography component="span" variant="caption">v{c.version}</Typography></TableCell>
              <TableCell>{c.title}</TableCell>
              <TableCell>{c.category.toLowerCase()}</TableCell>
              <TableCell>{c.executionMode.replace('_', ' ').toLowerCase()}</TableCell>
              <TableCell>{c.requirementKeys.join(', ')}</TableCell>
              <TableCell><StatusChip status={c.latest?.status} label={c.latest?.label} /></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {selected && <CaseDialog project={project} testCase={selected} onClose={() => setSelected(null)} />}
    </>
  );
}

function CaseDialog({ project, testCase, onClose }: { project: Project; testCase: TestCase; onClose: () => void }) {
  const queryClient = useQueryClient();
  const detail = useQuery({ queryKey: ['test-case', testCase.id], queryFn: () => testingApi.testCase(testCase.id) });
  const canRecord = project.allowedOperations.includes('TEST_MANUAL_RECORD');
  const canRaise = project.allowedOperations.includes('DEFECT_RAISE');
  const [raiseFrom, setRaiseFrom] = useState<string | null>(null);
  const [raised, setRaised] = useState<string | null>(null);
  const [status, setStatus] = useState<ExecStatus>('PASS');
  const [actual, setActual] = useState('');
  const [environment, setEnvironment] = useState('');
  const [correcting, setCorrecting] = useState<TestExecution | null>(null);
  const record = useMutation({
    mutationFn: () => testingApi.recordResult(testCase.id, { status, actual, environment, corrects: correcting?.id ?? null }),
    onSuccess: () => {
      setActual('');
      setCorrecting(null);
      queryClient.invalidateQueries({ queryKey: ['test-case', testCase.id] });
      queryClient.invalidateQueries({ queryKey: ['test-cases', project.id] });
    },
  });
  const c = detail.data?.case ?? testCase;
  const correctedIds = new Set((detail.data?.executions ?? []).map((e) => e.corrects).filter((x): x is string => !!x));
  const startCorrection = (e: TestExecution) => {
    setCorrecting(e);
    setStatus(e.status);
    setEnvironment(e.environment);
    setActual(e.actual);
  };
  return (
    <Dialog open onClose={onClose} maxWidth="md" fullWidth aria-labelledby="case-title">
      <DialogTitle id="case-title">{c.key} v{c.version} — {c.title}</DialogTitle>
      <DialogContent>
        <Stack spacing={1.5}>
          <Typography><strong>Objective:</strong> {c.objective}</Typography>
          {c.preconditions && <Typography><strong>Preconditions:</strong> {c.preconditions}</Typography>}
          <Box>
            <Typography><strong>Steps</strong></Typography>
            <Box component="ol" sx={{ my: 0 }}>{c.steps.map((s, i) => <li key={i}>{s}</li>)}</Box>
          </Box>
          <Typography><strong>Expected:</strong> {c.expected}</Typography>
          <Typography variant="body2" color="text.secondary">
            Requirements {c.requirementKeys.join(', ')} · {c.category.toLowerCase()} · tags {c.tags.join(', ') || '—'}
            {c.automationRef ? ` · script ${c.automationRef}` : ''}
            {c.nfrTarget ? ` · target ${c.nfrTarget.metric} ${c.nfrTarget.operator} ${c.nfrTarget.value} (${c.nfrTarget.requirementKey})` : ''}
          </Typography>
          <Typography variant="h6" component="h3">Executions</Typography>
          {detail.data && detail.data.executions.length === 0 && <Typography color="text.secondary">Not executed yet.</Typography>}
          {detail.data && detail.data.executions.length > 0 && (
            <Table size="small" aria-label="Executions">
              <TableHead>
                <TableRow><TableCell>When</TableCell><TableCell>Result</TableCell><TableCell>Environment</TableCell>
                  <TableCell>Commit</TableCell><TableCell>Actual</TableCell>{canRaise && <TableCell />}
                  {canRecord && <TableCell />}</TableRow>
              </TableHead>
              <TableBody>
                {detail.data.executions.map((e) => (
                  <TableRow key={e.id}>
                    <TableCell>{new Date(e.executedAt).toLocaleString()}</TableCell>
                    <TableCell>
                      {e.label === 'AI-HEURISTIC'
                        ? <Chip size="small" variant="outlined" label={`AI heuristic · ${String(e.measurements?.heuristicVerdict ?? '').replace('_', ' ').toLowerCase()}`} />
                        : <StatusChip status={e.status} label={e.label} />}
                      {e.nfrResult && <Typography variant="caption" sx={{ display: "block" }}>{e.nfrResult.replaceAll('_', ' ').toLowerCase()}</Typography>}
                    </TableCell>
                    <TableCell>
                      {e.environment || '—'}
                      {correctedIds.has(e.id) && <Typography variant="caption" sx={{ display: 'block' }}>corrected later; not counted</Typography>}
                      {e.corrects && <Typography variant="caption" sx={{ display: 'block' }}>correction of an earlier result</Typography>}
                    </TableCell>
                    <TableCell>{e.commitSha?.slice(0, 10) ?? '—'}</TableCell>
                    <TableCell sx={{ whiteSpace: 'pre-wrap', maxWidth: 320 }}>{e.actual}</TableCell>
                    {canRaise && (
                      <TableCell>
                        {(e.status === 'FAIL' || e.status === 'BLOCKED') && e.label !== 'AI-HEURISTIC' && (
                          <Button size="small" onClick={() => setRaiseFrom(e.id)}>Raise defect</Button>
                        )}
                      </TableCell>
                    )}
                    {canRecord && (
                      <TableCell>
                        {e.label === 'HUMAN-EXECUTED' && !correctedIds.has(e.id) && c.status === 'ACTIVE' && (
                          <Button size="small" onClick={() => startCorrection(e)}>Correct</Button>
                        )}
                      </TableCell>
                    )}
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
          {raised && <Alert severity="success">Raised {raised}. It is listed under Defects.</Alert>}
          {raiseFrom && (
            <RaiseDefectDialog project={project} executionId={raiseFrom} onClose={() => setRaiseFrom(null)}
              onRaised={(d) => setRaised(d.defectKey)} />
          )}
          {canRecord && c.status === 'ACTIVE' && (
            <Box component="form" aria-label="Record a manual result"
              onSubmit={(ev) => { ev.preventDefault(); record.mutate(); }}>
              <Typography variant="h6" component="h3">{correcting ? 'Correct a result' : 'Record a manual result'}</Typography>
              <Typography variant="body2" color="text.secondary" gutterBottom>
                Recorded as human-executed with your name (FR-TST-015).
                {correcting && ` It corrects the result of ${new Date(correcting.executedAt).toLocaleString()}, which is kept but no longer counted.`}
              </Typography>
              {record.error && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(record.error)}</Alert>}
              <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
                <TextField select label="Result" value={status} onChange={(e) => setStatus(e.target.value as ExecStatus)} sx={{ minWidth: 140 }}>
                  {(['PASS', 'FAIL', 'BLOCKED', 'NOT_RUN'] as ExecStatus[]).map((s) => <MenuItem key={s} value={s}>{s.replace('_', ' ').toLowerCase()}</MenuItem>)}
                </TextField>
                <TextField label="Environment" value={environment} onChange={(e) => setEnvironment(e.target.value)} />
                <TextField label="Actual result" value={actual} onChange={(e) => setActual(e.target.value)} sx={{ flexGrow: 1 }} />
              </Stack>
              <Button type="submit" variant="contained" sx={{ mt: 1 }} disabled={record.isPending}>
                {correcting ? 'Record correction' : 'Record result'}
              </Button>
              {correcting && <Button sx={{ mt: 1, ml: 1 }} onClick={() => setCorrecting(null)}>Cancel correction</Button>}
            </Box>
          )}
        </Stack>
      </DialogContent>
      <DialogActions><Button onClick={onClose}>Close</Button></DialogActions>
    </Dialog>
  );
}

function SuitesView({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const suites = useQuery({ queryKey: ['test-suites', project.id], queryFn: () => testingApi.suites(project.id) });
  const runs = useQuery({
    queryKey: ['test-suite-runs', project.id], queryFn: () => testingApi.runs(project.id),
    refetchInterval: (q) => (q.state.data?.some((r) => r.status === 'RUNNING') ? 3000 : false),
  });
  const canDesign = project.allowedOperations.includes('TEST_DESIGN');
  const canRun = project.allowedOperations.includes('TEST_EXECUTE');
  const [name, setName] = useState('');
  const [tags, setTags] = useState('');
  const [runner, setRunner] = useState('PYTEST');
  const [env, setEnv] = useState('');
  const create = useMutation({
    mutationFn: () => testingApi.createSuite(project.id, {
      name, tags: tags.split(',').map((t) => t.trim()).filter(Boolean), runner, ...(env.trim() ? { environmentAsset: env.trim() } : {}),
    }),
    onSuccess: () => { setName(''); setTags(''); setEnv(''); queryClient.invalidateQueries({ queryKey: ['test-suites', project.id] }); },
  });
  const run = useMutation({
    mutationFn: (key: string) => testingApi.runSuite(project.id, key),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['test-suite-runs', project.id] }),
  });
  return (
    <Stack spacing={2}>
      {(create.error || run.error) && <Alert severity="error">{errorMessage(create.error ?? run.error)}</Alert>}
      <Table size="small" aria-label="Test suites">
        <TableHead><TableRow><TableCell>Suite</TableCell><TableCell>Name</TableCell><TableCell>Tags</TableCell>
          <TableCell>Runner</TableCell><TableCell>Environment</TableCell><TableCell /></TableRow></TableHead>
        <TableBody>
          {(suites.data ?? []).map((s) => (
            <TableRow key={s.id}>
              <TableCell>{s.key}</TableCell><TableCell>{s.name}</TableCell><TableCell>{s.tags.join(', ')}</TableCell>
              <TableCell>{s.runner}</TableCell><TableCell>{s.environmentAsset ?? '—'}</TableCell>
              <TableCell>{canRun && <Button size="small" onClick={() => run.mutate(s.key)} disabled={run.isPending}>Run {s.key}</Button>}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <UnavailableNote project={project} op="TEST_DESIGN" action="Creating suites" />
      {canDesign && (
        <Box component="form" aria-label="New suite" onSubmit={(e) => { e.preventDefault(); create.mutate(); }}>
          <Stack direction={{ xs: 'column', md: 'row' }} spacing={1}>
            <TextField label="Suite name" value={name} onChange={(e) => setName(e.target.value)} required />
            <TextField label="Tags (comma-separated)" value={tags} onChange={(e) => setTags(e.target.value)} required />
            <TextField select label="Runner" value={runner} onChange={(e) => setRunner(e.target.value)} sx={{ minWidth: 180 }}>
              {['PROJECT_COMMANDS', 'PYTEST', 'PLAYWRIGHT', 'K6'].map((r) => <MenuItem key={r} value={r}>{r}</MenuItem>)}
            </TextField>
            <TextField label="Environment descriptor" value={env} onChange={(e) => setEnv(e.target.value)} placeholder="env/web.yaml" />
            <Button type="submit" variant="outlined" disabled={create.isPending}>Add suite</Button>
          </Stack>
        </Box>
      )}
      <Typography variant="h6" component="h3">Recent runs</Typography>
      <Table size="small" aria-label="Suite runs">
        <TableHead><TableRow><TableCell>Started</TableCell><TableCell>Runner</TableCell><TableCell>Cases</TableCell>
          <TableCell>Results</TableCell><TableCell>Notes</TableCell></TableRow></TableHead>
        <TableBody>
          {(runs.data ?? []).map((r) => (
            <TableRow key={r.id}>
              <TableCell>{new Date(r.createdAt).toLocaleString()}</TableCell>
              <TableCell>{r.runner}</TableCell>
              <TableCell>{r.selectedCases.map((c) => c.key).join(', ')}</TableCell>
              <TableCell>{r.status === 'RUNNING' ? 'Running…'
                : `${r.summary?.PASS ?? 0} pass · ${r.summary?.FAIL ?? 0} fail · ${r.summary?.BLOCKED ?? 0} blocked · ${r.summary?.NOT_RUN ?? 0} not run`}</TableCell>
              <TableCell>{r.summary?.notes?.join('; ') || (r.summary?.runOutcome && r.summary.runOutcome !== 'EXITED' ? r.summary.runOutcome : '')}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Stack>
  );
}

function CoverageView({ project }: { project: Project }) {
  const q = useQuery({ queryKey: ['coverage', project.id], queryFn: () => testingApi.coverage(project.id), refetchOnMount: 'always' });
  if (q.isPending) return <Typography>Loading…</Typography>;
  if (q.error) return <Alert severity="error">{errorMessage(q.error)}</Alert>;
  const c = q.data;
  if (c.baselineNo === null) return <Typography color="text.secondary">Coverage is computed against the approved baseline; there is none yet.</Typography>;
  return (
    <>
      <Typography gutterBottom>
        Baseline {c.baselineNo}: {c.covered} of {c.requirements} requirements have test cases; {c.passing} pass.
      </Typography>
      <Table size="small" aria-label="Requirement coverage">
        <TableHead><TableRow><TableCell>Requirement</TableCell><TableCell>Text</TableCell><TableCell>Cases</TableCell>
          <TableCell>Status</TableCell></TableRow></TableHead>
        <TableBody>
          {c.rows.map((r) => (
            <TableRow key={r.key}>
              <TableCell>{r.key}</TableCell>
              <TableCell>{r.text}</TableCell>
              <TableCell>{r.cases.map((x) => `${x.key} (${(x.latestStatus ?? 'not run').toLowerCase()})`).join(', ') || '—'}</TableCell>
              <TableCell><StatusChip status={r.status} /></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </>
  );
}

function ReportView({ project }: { project: Project }) {
  const q = useQuery({ queryKey: ['test-report', project.id], queryFn: () => testingApi.report(project.id), refetchOnMount: 'always' });
  if (q.isPending) return <Typography>Loading…</Typography>;
  if (q.error) return <Alert severity="error">{errorMessage(q.error)}</Alert>;
  const r = q.data;
  const line = (m: Record<string, number>) => `${m.PASS} pass · ${m.FAIL} fail · ${m.BLOCKED} blocked · ${m.NOT_RUN} not run`;
  return (
    <Stack spacing={1.5} role="group" aria-label="Test report">
      <Typography variant="body2" color="text.secondary">{r.basis}</Typography>
      <Typography>Functional: {line(r.functional)}</Typography>
      <Typography>Non-functional: {line(r.nonFunctional)}</Typography>
      <Typography>By label: {r.byLabel.AUTOMATED} automated · {r.byLabel['HUMAN-EXECUTED']} human-executed · {r.byLabel['AI-HEURISTIC']} AI heuristic</Typography>
      <Typography>Cases not executed: {r.casesNotExecuted}</Typography>
      {r.failingOrBlocked.length > 0 && (
        <Box>
          <Typography variant="h6" component="h3">Failing or blocked</Typography>
          {r.failingOrBlocked.map((f, i) => (
            <Typography key={i} variant="body2">{f.case} {f.title}{f.environment ? ` [${f.environment}]` : ''}: {f.status.toLowerCase()} — {f.actual}</Typography>
          ))}
        </Box>
      )}
      {r.performance.length > 0 && (
        <Box>
          <Typography variant="h6" component="h3">Performance</Typography>
          {r.performance.map((p, i) => (
            <Typography key={i} variant="body2">{p.case} {p.title}: {p.result.replaceAll('_', ' ').toLowerCase()}
              {p.measurements?.['http_req_duration.p(95)'] !== undefined ? ` · p95 ${Number(p.measurements['http_req_duration.p(95)']).toFixed(1)} ms` : ''}</Typography>
          ))}
        </Box>
      )}
      {r.aiHeuristic.length > 0 && (
        <Box>
          <Typography variant="h6" component="h3">AI heuristic reviews (not pass or fail)</Typography>
          {r.aiHeuristic.map((h, i) => <Typography key={i} variant="body2">{h.case}: {h.verdict?.replace('_', ' ').toLowerCase()} — {h.observations}</Typography>)}
        </Box>
      )}
    </Stack>
  );
}

function AssetsView({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: ['test-assets', project.id], queryFn: () => testingApi.assets(project.id) });
  const [path, setPath] = useState<string | null>(null);
  const content = useQuery({ queryKey: ['test-asset', project.id, path], queryFn: () => testingApi.asset(project.id, path!), enabled: !!path });
  const [draft, setDraft] = useState<string | null>(null);
  const canEdit = project.allowedOperations.includes('TEST_DESIGN');
  const save = useMutation({
    mutationFn: () => testingApi.writeAsset(project.id, path!, draft ?? '', content.data?.version ?? 0),
    onSuccess: () => {
      setDraft(null);
      queryClient.invalidateQueries({ queryKey: ['test-assets', project.id] });
      queryClient.invalidateQueries({ queryKey: ['test-asset', project.id, path] });
    },
  });
  return (
    <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
      <Box sx={{ minWidth: 240 }}>
        <Typography variant="body2" color="text.secondary" gutterBottom>
          Test scripts are versioned here, not in the repository; runs see them read-only.
        </Typography>
        {(list.data ?? []).length === 0 && <Typography color="text.secondary">No test assets yet.</Typography>}
        <Box component="ul" aria-label="Test asset files" sx={{ pl: 2 }}>
          {(list.data ?? []).map((a) => (
            <li key={a.path}>
              <Button size="small" onClick={() => { setPath(a.path); setDraft(null); }}>{a.path}</Button>
              <Typography component="span" variant="caption">v{a.version}</Typography>
            </li>
          ))}
        </Box>
      </Box>
      {path && (
        <Box sx={{ flexGrow: 1 }}>
          <Typography variant="subtitle1">{path}</Typography>
          {save.error && <Alert severity="error">{errorMessage(save.error)}</Alert>}
          <TextField multiline fullWidth minRows={12} value={draft ?? content.data?.content ?? ''}
            onChange={(e) => setDraft(e.target.value)} slotProps={{ input: { readOnly: !canEdit, sx: { fontFamily: 'monospace', fontSize: 13 } } }}
            label="Content" />
          {canEdit && draft !== null && <Button sx={{ mt: 1 }} variant="contained" onClick={() => save.mutate()} disabled={save.isPending}>Save new version</Button>}
        </Box>
      )}
    </Stack>
  );
}
