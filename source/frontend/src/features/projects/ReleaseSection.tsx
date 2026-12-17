import {
  Alert,
  Box,
  Button,
  Chip,
  Link,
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
import type { Project } from '../../api/projects';
import { type Evidence, releaseApi, STAGE_LABELS } from '../../api/release';
import { errorMessage } from '../auth/AuthCard';
import { GatedButton } from './Unavailable';

/** Where a piece of evidence is shown: a run's log, or the section holding the record. */
function evidenceHref(projectId: string, e: Evidence): { href: string; external: boolean } {
  if (e.type === 'RUN') return { href: `/api/v1/runs/${e.id}/log`, external: true };
  const section: Record<string, string> = {
    BASELINE: 'requirements', ARCHITECTURE: 'architecture', TASK: 'development', EXECUTION: 'testing', SCAN: 'security',
    SECURITY_SCOPE: 'security', FINDING: 'security', DEFECT: 'defects', DOCUMENT_VERSION: 'generated', DEVIATION: 'release',
    RELEASE: 'release',
  };
  return { href: `/projects/${projectId}/${section[e.type] ?? 'traceability'}`, external: false };
}

const STATUS_COLOR: Record<string, 'default' | 'success' | 'warning' | 'error' | 'info'> = {
  PREPARING: 'info', CANDIDATE: 'warning', RELEASED: 'success', SUPERSEDED: 'default', FAILED: 'error',
};

/**
 * Release (FR-RLS-001..005): every release criterion with its evidence, the separate stage-complete
 * statuses, deviations the Owner records, the deployment verification, and the releases with their
 * packages. The project becomes ready for release only from the evaluation; the Owner's final
 * release approval is given under Approvals.
 */
export function ReleaseSection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const ops = new Set(project.allowedOperations);
  const readiness = useQuery({ queryKey: ['release-readiness', project.id], queryFn: () => releaseApi.readiness(project.id),
    refetchOnMount: 'always' });
  const stages = useQuery({ queryKey: ['stage-status', project.id], queryFn: () => releaseApi.stages(project.id) });
  const releases = useQuery({ queryKey: ['releases', project.id], queryFn: () => releaseApi.releases(project.id) });
  const deviations = useQuery({ queryKey: ['release-deviations', project.id], queryFn: () => releaseApi.deviations(project.id) });
  const verifications = useQuery({ queryKey: ['deployment-verifications', project.id],
    queryFn: () => releaseApi.verifications(project.id) });
  const [label, setLabel] = useState('');
  const [deviation, setDeviation] = useState({ requirementKey: '', reason: '' });
  const [message, setMessage] = useState<{ severity: 'success' | 'error'; text: string } | null>(null);
  const refresh = () => {
    for (const key of ['release-readiness', 'stage-status', 'releases', 'release-deviations', 'deployment-verifications', 'project']) {
      void queryClient.invalidateQueries({ queryKey: [key, project.id] });
    }
  };
  const onError = (e: unknown) => setMessage({ severity: 'error', text: errorMessage(e) });
  const prepare = useMutation({
    mutationFn: () => releaseApi.prepare(project.id, label.trim()),
    onSuccess: (r) => { setMessage({ severity: 'success', text: `${r.key} is being prepared.` }); setLabel(''); refresh(); },
    onError,
  });
  const verify = useMutation({
    mutationFn: () => releaseApi.verify(project.id),
    onSuccess: () => { setMessage({ severity: 'success', text: 'Deployment verification started in the sandbox.' }); refresh(); },
    onError,
  });
  const record = useMutation({
    mutationFn: () => releaseApi.recordDeviation(project.id, deviation.requirementKey.trim(), deviation.reason.trim()),
    onSuccess: () => { setMessage({ severity: 'success', text: 'Deviation recorded.' }); setDeviation({ requirementKey: '', reason: '' }); refresh(); },
    onError,
  });
  const withdraw = useMutation({
    mutationFn: (id: string) => releaseApi.withdrawDeviation(id),
    onSuccess: () => { setMessage({ severity: 'success', text: 'Deviation withdrawn.' }); refresh(); },
    onError,
  });
  const r = readiness.data;
  const metCount = r ? r.criteria.filter((c) => c.met).length : 0;

  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 2 }}>
          <Typography variant="h5" component="h2">Release readiness</Typography>
          {r && (
            <Chip color={r.ready ? 'success' : 'default'}
              label={r.ready ? 'Ready for release' : `${metCount} of ${r.criteria.length} criteria met`} />
          )}
        </Stack>
        {message && <Alert severity={message.severity} sx={{ mb: 2 }}>{message.text}</Alert>}
        {readiness.isError && <Alert severity="error">{errorMessage(readiness.error)}</Alert>}
        {r && (
          <>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
              Evaluated at commit {r.commitSha ? <code>{r.commitSha.slice(0, 12)}</code> : 'none'}. A release candidate is prepared
              automatically when every criterion except REL-14 is met; the Owner then gives the final release approval under Approvals.
            </Typography>
            {r.ready && r.openRelease && (
              <Alert severity="info" sx={{ mb: 1 }}>
                {r.openRelease.key} awaits the Owner's final release approval.{' '}
                <Link component={RouterLink} to={`/projects/${project.id}/approvals`}>Open Approvals</Link>
              </Alert>
            )}
            <Table size="small" aria-label="Release criteria">
              <TableHead>
                <TableRow><TableCell>Criterion</TableCell><TableCell>Status</TableCell><TableCell>Detail</TableCell><TableCell>Evidence</TableCell></TableRow>
              </TableHead>
              <TableBody>
                {r.criteria.map((c) => (
                  <TableRow key={c.id}>
                    <TableCell><strong>{c.id}</strong> {c.title}</TableCell>
                    <TableCell><Chip size="small" color={c.met ? 'success' : 'error'} label={c.met ? 'Met' : 'Not met'} /></TableCell>
                    <TableCell>{c.detail}</TableCell>
                    <TableCell>
                      {c.evidence.length === 0 ? '—' : (
                        <Stack spacing={0.5}>
                          {c.evidence.slice(0, 6).map((e) => {
                            const target = evidenceHref(project.id, e);
                            return target.external
                              ? <Link key={e.type + e.id} href={target.href} target="_blank" rel="noopener">{e.label}</Link>
                              : <Link key={e.type + e.id} component={RouterLink} to={target.href}>{e.label}</Link>;
                          })}
                          {c.evidence.length > 6 && <Typography variant="caption">and {c.evidence.length - 6} more</Typography>}
                        </Stack>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
            <Typography variant="body2" sx={{ mt: 1 }}>Required documents: {r.requiredDocuments.join(', ')}</Typography>
          </>
        )}
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3" gutterBottom>Stage status</Typography>
        <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap' }} role="group" aria-label="Stage status">
          {stages.data?.stages.map((s) => (
            <Chip key={s.status} color={s.met ? 'success' : 'default'} title={s.reasons.join(' ')}
              label={`${STAGE_LABELS[s.status] ?? s.status}: ${s.met ? 'yes' : 'no'}`} />
          ))}
          {stages.data && stages.data.stages.length === 0 && <Typography color="text.secondary">Not evaluated yet.</Typography>}
        </Stack>
        {stages.data?.stages.filter((s) => !s.met).map((s) => (
          <Typography key={s.status} variant="body2" color="text.secondary">{STAGE_LABELS[s.status] ?? s.status}: {s.reasons.join(' ')}</Typography>
        ))}
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3" gutterBottom>Deployment verification</Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
          Runs the build and test commands of the current Installation &amp; Deployment Guide on a fresh copy of the source in the sandbox (REL-13).
        </Typography>
        <GatedButton project={project} op="RELEASE_PREPARE" variant="outlined" onClick={() => verify.mutate()} disabled={verify.isPending}
          sx={{ mb: 1 }}>Verify deployment</GatedButton>
        {verifications.data && verifications.data.length > 0 && (
          <Table size="small" aria-label="Deployment verifications">
            <TableHead><TableRow><TableCell>Started</TableCell><TableCell>Commit</TableCell><TableCell>Environment</TableCell><TableCell>Log</TableCell></TableRow></TableHead>
            <TableBody>
              {verifications.data.map((v) => (
                <TableRow key={v.id}>
                  <TableCell>{new Date(v.createdAt).toLocaleString()}</TableCell>
                  <TableCell><code>{v.commitSha.slice(0, 12)}</code></TableCell>
                  <TableCell>{v.environment ?? '—'}</TableCell>
                  <TableCell><Link href={`/api/v1/runs/${v.runId}/log`} target="_blank" rel="noopener">Run log</Link></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3" gutterBottom>Traceability deviations</Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
          A requirement without a linked test case meets REL-12 only with a deviation the Owner records with a reason.
        </Typography>
        {deviations.data && deviations.data.length > 0 && (
          <Table size="small" aria-label="Deviations">
            <TableHead><TableRow><TableCell>Requirement</TableCell><TableCell>Reason</TableCell><TableCell>Status</TableCell><TableCell /></TableRow></TableHead>
            <TableBody>
              {deviations.data.map((d) => (
                <TableRow key={d.id}>
                  <TableCell>{d.requirementKey}</TableCell>
                  <TableCell>{d.reason}</TableCell>
                  <TableCell>{d.withdrawnAt ? 'Withdrawn' : 'Active'}</TableCell>
                  <TableCell>
                    {!d.withdrawnAt && ops.has('RELEASE_DEVIATION_RECORD') && (
                      <Button size="small" onClick={() => withdraw.mutate(d.id)} disabled={withdraw.isPending}>Withdraw</Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        {ops.has('RELEASE_DEVIATION_RECORD') && (
          <Stack direction="row" spacing={1} sx={{ mt: 1, alignItems: 'flex-start' }}>
            <TextField size="small" label="Requirement" value={deviation.requirementKey}
              onChange={(e) => setDeviation({ ...deviation, requirementKey: e.target.value })} />
            <TextField size="small" label="Reason" value={deviation.reason} sx={{ flexGrow: 1 }}
              onChange={(e) => setDeviation({ ...deviation, reason: e.target.value })} />
            <Button variant="outlined" onClick={() => record.mutate()}
              disabled={record.isPending || !deviation.requirementKey.trim() || deviation.reason.trim().length < 10}>Record deviation</Button>
          </Stack>
        )}
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3" gutterBottom>Releases</Typography>
        {ops.has('RELEASE_PREPARE') && r?.preparable && !r.openRelease && (
          <Stack direction="row" spacing={1} sx={{ mb: 1 }}>
            <TextField size="small" label="Version label (optional)" value={label} onChange={(e) => setLabel(e.target.value)} />
            <Button variant="contained" onClick={() => prepare.mutate()} disabled={prepare.isPending}>Prepare release</Button>
          </Stack>
        )}
        {releases.data && releases.data.length === 0 && <Typography color="text.secondary">No release has been prepared.</Typography>}
        {releases.data && releases.data.length > 0 && (
          <Table size="small" aria-label="Releases">
            <TableHead>
              <TableRow><TableCell>Release</TableCell><TableCell>Status</TableCell><TableCell>Commit</TableCell><TableCell>Detail</TableCell><TableCell>Package</TableCell></TableRow>
            </TableHead>
            <TableBody>
              {releases.data.map((x) => (
                <TableRow key={x.id}>
                  <TableCell><strong>{x.key}</strong> {x.label}</TableCell>
                  <TableCell><Chip size="small" color={STATUS_COLOR[x.status]} label={x.status} /></TableCell>
                  <TableCell><code>{x.commitSha.slice(0, 12)}</code></TableCell>
                  <TableCell>{x.detail || (x.releasedAt ? `Released ${new Date(x.releasedAt).toLocaleString()}` : '—')}</TableCell>
                  <TableCell>
                    {x.packageSha256 ? (
                      <Box>
                        <Link href={releaseApi.packageUrl(x.id)}>Download</Link>
                        <Typography variant="caption" component="div" sx={{ wordBreak: 'break-all' }}>SHA-256 {x.packageSha256}</Typography>
                      </Box>
                    ) : '—'}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </Paper>
    </Stack>
  );
}
