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
import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { type AuditFilter, auditApi } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';

const toInstant = (local: string) => (local ? new Date(local).toISOString() : undefined);

/** Administration > Audit: search, CSV export and hash-chain verification (FR-AUD-003, FR-AUD-004). */
export function AuditPage() {
  const [form, setForm] = useState({ eventType: '', actorId: '', projectId: '', from: '', to: '' });
  const [filter, setFilter] = useState<AuditFilter>({});
  const [page, setPage] = useState(0);
  const records = useQuery({ queryKey: ['audit', filter, page], queryFn: () => auditApi.search(filter, page) });
  const verify = useMutation({ mutationFn: auditApi.verify });
  const apply = () => {
    setPage(0);
    setFilter({ eventType: form.eventType.trim().toUpperCase() || undefined, actorId: form.actorId.trim() || undefined,
      projectId: form.projectId.trim() || undefined, from: toInstant(form.from), to: toInstant(form.to) });
  };
  const field = (key: keyof typeof form, label: string, type = 'text') => (
    <TextField size="small" label={label} type={type} value={form[key]} slotProps={type === 'datetime-local' ? { inputLabel: { shrink: true } } : undefined}
      onChange={(e) => setForm({ ...form, [key]: e.target.value })} />
  );
  const data = records.data;
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Audit log</Typography>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap', alignItems: 'center' }} component="form"
          onSubmit={(e) => { e.preventDefault(); apply(); }} aria-label="Audit filters">
          {field('eventType', 'Event type')}
          {field('actorId', 'Actor ID')}
          {field('projectId', 'Project ID')}
          {field('from', 'From', 'datetime-local')}
          {field('to', 'To', 'datetime-local')}
          <Button type="submit" variant="contained">Search</Button>
          <Button component="a" href={auditApi.exportUrl(filter)} download>Export CSV</Button>
        </Stack>
      </Paper>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Stack direction="row" spacing={2} sx={{ alignItems: 'center' }}>
          <Button variant="outlined" onClick={() => verify.mutate()} disabled={verify.isPending}>Verify hash chain</Button>
          {verify.data && (verify.data.intact
            ? <Alert severity="success" sx={{ flexGrow: 1 }}>The chain is intact: {verify.data.recordsChecked} records checked
                {verify.data.archivedThroughSeq ? ` (records up to ${verify.data.archivedThroughSeq} are archived; the chain continues from their anchor)` : ''}.</Alert>
            : <Alert severity="error" sx={{ flexGrow: 1 }}>The chain is broken at record {verify.data.firstBrokenSeq} ({verify.data.recordsChecked} checked).</Alert>)}
          {verify.isError && <Alert severity="error">{errorMessage(verify.error)}</Alert>}
        </Stack>
      </Paper>
      {records.isError && <Alert severity="error">{errorMessage(records.error)}</Alert>}
      {data && (
        <Paper variant="outlined" sx={{ p: 2, overflowX: 'auto' }}>
          <Typography variant="body2" sx={{ mb: 1 }}>{data.total} records</Typography>
          <Table size="small" aria-label="Audit records">
            <TableHead>
              <TableRow><TableCell>#</TableCell><TableCell>Time</TableCell><TableCell>Event</TableCell><TableCell>Outcome</TableCell>
                <TableCell>Actor</TableCell><TableCell>Project</TableCell><TableCell>Details</TableCell></TableRow>
            </TableHead>
            <TableBody>
              {data.items.map((r) => (
                <TableRow key={r.seq}>
                  <TableCell>{r.seq}</TableCell>
                  <TableCell>{new Date(r.occurredAt).toLocaleString()}</TableCell>
                  <TableCell><code>{r.eventType}</code></TableCell>
                  <TableCell><Chip size="small" label={r.outcome} color={r.outcome === 'SUCCESS' ? 'default' : 'warning'} /></TableCell>
                  <TableCell>{r.actorId ? <Link component="button" onClick={() => setForm({ ...form, actorId: r.actorId ?? '' })}>{r.actorId.slice(0, 8)}</Link> : r.actorType}</TableCell>
                  <TableCell>{r.projectId ? r.projectId.slice(0, 8) : '—'}</TableCell>
                  <TableCell><Box component="code" sx={{ fontSize: 12, wordBreak: 'break-all' }}>{JSON.stringify(r.target)}</Box></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <Stack direction="row" spacing={1} sx={{ mt: 1 }}>
            <Button disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</Button>
            <Button disabled={(page + 1) * data.size >= data.total} onClick={() => setPage(page + 1)}>Older</Button>
          </Stack>
        </Paper>
      )}
      <RetentionPanel />
    </Stack>
  );
}

/** Retention and the operator's archives (DATA-09): AI-SEP never deletes audit records itself. */
function RetentionPanel() {
  const retention = useQuery({ queryKey: ['audit-retention'], queryFn: auditApi.retention });
  const r = retention.data;
  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby="audit-retention">
      <Typography variant="h6" component="h2" id="audit-retention">Retention and archives</Typography>
      {retention.isError && <Alert severity="error">{errorMessage(retention.error)}</Alert>}
      {r && (
        <Stack spacing={1}>
          <Typography variant="body2">
            {r.retentionDays === 0
              ? 'Audit records are kept online indefinitely (Settings > Audit retention).'
              : `Records are kept online for ${r.retentionDays} days. ${r.pastRetention} record(s) are older and can be archived by the operator with deployment/audit-archive.sh.`}
            {r.oldestRecordAt ? ` Oldest record online: ${new Date(r.oldestRecordAt).toLocaleString()}.` : ''}
          </Typography>
          {r.archives.length === 0
            ? <Typography variant="body2" color="text.secondary">No records have been archived.</Typography>
            : (
              <Table size="small" aria-label="Audit archives">
                <TableHead>
                  <TableRow><TableCell>Records</TableCell><TableCell>Period</TableCell><TableCell>Archive</TableCell><TableCell>Archived</TableCell></TableRow>
                </TableHead>
                <TableBody>
                  {r.archives.map((a) => (
                    <TableRow key={a.lastSeq}>
                      <TableCell>{a.firstSeq}–{a.lastSeq} ({a.records})</TableCell>
                      <TableCell>{new Date(a.oldestAt).toLocaleDateString()} – {new Date(a.newestAt).toLocaleDateString()}</TableCell>
                      <TableCell><code>{a.name}</code><br /><Box component="code" sx={{ fontSize: 11 }}>SHA-256 {a.sha256.slice(0, 16)}…</Box></TableCell>
                      <TableCell>{new Date(a.archivedAt).toLocaleString()}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
        </Stack>
      )}
    </Paper>
  );
}
