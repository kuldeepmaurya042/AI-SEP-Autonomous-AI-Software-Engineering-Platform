import {
  Alert,
  Box,
  Button,
  Chip,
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
import type { Project } from '../../api/projects';
import { NODE_TYPES, traceApi } from '../../api/traceability';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const list = (items: string[]) => (items.length ? items.join('; ') : '—');

/**
 * Traceability (DATA-11, FR-TST-012): the requirements traceability matrix and coverage computed
 * from links the modules derive from their records, the links themselves, and manual links that
 * contributors add and remove. Derived links follow their records and cannot be removed here.
 */
export function TraceabilitySection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const matrix = useQuery({ queryKey: ['rtm', project.id], queryFn: () => traceApi.matrix(project.id), refetchOnMount: 'always' });
  const links = useQuery({ queryKey: ['trace-links', project.id], queryFn: () => traceApi.links(project.id) });
  const canManage = project.allowedOperations.includes('TRACE_LINK_MANAGE');
  const [form, setForm] = useState({ fromType: 'RELEASE', fromId: '', toType: 'REQUIREMENT', toId: '', linkType: 'RELATES_TO', label: '' });
  const [message, setMessage] = useState<{ severity: 'success' | 'error'; text: string } | null>(null);
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: ['trace-links', project.id] });
    void queryClient.invalidateQueries({ queryKey: ['rtm', project.id] });
  };
  const add = useMutation({
    mutationFn: () => traceApi.add(project.id, form),
    onSuccess: () => { setMessage({ severity: 'success', text: 'Link added.' }); setForm({ ...form, fromId: '', toId: '', label: '' }); refresh(); },
    onError: (e) => setMessage({ severity: 'error', text: errorMessage(e) }),
  });
  const remove = useMutation({
    mutationFn: (id: string) => traceApi.remove(id),
    onSuccess: () => { setMessage({ severity: 'success', text: 'Link removed.' }); refresh(); },
    onError: (e) => setMessage({ severity: 'error', text: errorMessage(e) }),
  });
  const c = matrix.data?.coverage;

  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 2 }}>
        <Typography variant="h5" component="h2">Traceability</Typography>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
          <Typography variant="body2">Export RTM:</Typography>
          <Link href={traceApi.exportUrl(project.id, 'xlsx')}>Excel</Link>
          <Link href={traceApi.exportUrl(project.id, 'csv')}>CSV</Link>
        </Stack>
      </Stack>
      {message && <Alert severity={message.severity} sx={{ mb: 2 }}>{message.text}</Alert>}
      {matrix.isError && <Alert severity="error">{errorMessage(matrix.error)}</Alert>}
      {c && (
        <Stack direction="row" spacing={1} sx={{ mb: 2, flexWrap: 'wrap' }} role="group" aria-label="Coverage">
          <Chip label={`${c.requirements} requirements`} />
          <Chip label={`${c.withDesign} designed`} />
          <Chip label={`${c.withTasks} with tasks`} />
          <Chip label={`${c.withCommits} with commits`} />
          <Chip label={`${c.withTests} tested`} />
          <Chip color={c.passing === c.requirements && c.requirements > 0 ? 'success' : 'default'} label={`${c.passing} all passing`} />
          <Chip label={`${c.withDocuments} documented`} />
          <Chip label={`${c.links} links`} />
        </Stack>
      )}
      {matrix.data && matrix.data.rows.length === 0 && (
        <Alert severity="info">There is no approved requirement baseline to trace yet.</Alert>
      )}
      {matrix.data && matrix.data.rows.length > 0 && (
        <Box sx={{ overflowX: 'auto', mb: 3 }}>
          <Table size="small" aria-label="Requirements traceability matrix">
            <TableHead>
              <TableRow>
                {['Requirement', 'Design', 'Tasks', 'Commits', 'Test results', 'Defects', 'Findings', 'Documents'].map((h) => (
                  <TableCell key={h}>{h}</TableCell>
                ))}
              </TableRow>
            </TableHead>
            <TableBody>
              {matrix.data.rows.map((r) => (
                <TableRow key={r.requirement}>
                  <TableCell><strong>{r.requirement}</strong> <Typography variant="caption">{r.text}</Typography></TableCell>
                  <TableCell>{list(r.design)}</TableCell>
                  <TableCell>{list(r.tasks)}</TableCell>
                  <TableCell>{list(r.commits)}</TableCell>
                  <TableCell>{list(r.results)}</TableCell>
                  <TableCell>{list(r.defects)}</TableCell>
                  <TableCell>{list(r.findings)}</TableCell>
                  <TableCell>{list(r.documents)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </Box>
      )}
      <Typography variant="h6" component="h3">Links</Typography>
      <UnavailableNote project={project} op="TRACE_LINK_MANAGE" action="Adding links" />
      {canManage && (
        <Stack direction="row" spacing={1} sx={{ my: 1, flexWrap: 'wrap', alignItems: 'center' }} component="form"
          aria-label="Add a link" onSubmit={(e) => { e.preventDefault(); add.mutate(); }}>
          <TextField select size="small" label="From" value={form.fromType} onChange={(e) => setForm({ ...form, fromType: e.target.value })}>
            {NODE_TYPES.map((t) => <MenuItem key={t} value={t}>{t}</MenuItem>)}
          </TextField>
          <TextField size="small" label="From ID" value={form.fromId} onChange={(e) => setForm({ ...form, fromId: e.target.value })} />
          <TextField size="small" label="Link type" value={form.linkType} onChange={(e) => setForm({ ...form, linkType: e.target.value })} />
          <TextField select size="small" label="To" value={form.toType} onChange={(e) => setForm({ ...form, toType: e.target.value })}>
            {NODE_TYPES.map((t) => <MenuItem key={t} value={t}>{t}</MenuItem>)}
          </TextField>
          <TextField size="small" label="To ID" value={form.toId} onChange={(e) => setForm({ ...form, toId: e.target.value })} />
          <TextField size="small" label="Label" value={form.label} onChange={(e) => setForm({ ...form, label: e.target.value })} />
          <Button type="submit" variant="contained" size="small" disabled={!form.fromId.trim() || !form.toId.trim() || add.isPending}>
            Add link
          </Button>
        </Stack>
      )}
      <Table size="small" aria-label="Trace links">
        <TableHead>
          <TableRow><TableCell>From</TableCell><TableCell>Link</TableCell><TableCell>To</TableCell><TableCell>Origin</TableCell><TableCell /></TableRow>
        </TableHead>
        <TableBody>
          {(links.data ?? []).map((l) => (
            <TableRow key={l.id}>
              <TableCell>{l.fromType} {l.fromId}</TableCell>
              <TableCell>{l.linkType}{l.label ? ` (${l.label})` : ''}</TableCell>
              <TableCell>{l.toType} {l.toId}</TableCell>
              <TableCell>{l.origin === 'MANUAL' ? 'Manual' : 'Derived'}</TableCell>
              <TableCell align="right">
                {canManage && l.origin === 'MANUAL' && (
                  <Button size="small" color="error" onClick={() => remove.mutate(l.id)}>Remove</Button>
                )}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Paper>
  );
}
