import {
  Alert,
  Button,
  Chip,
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
import { documentsApi } from '../../api/documents';
import { executionApi } from '../../api/execution';
import { errorMessage } from '../auth/AuthCard';

/** Execution host status, registered sandbox images, egress allowlist (FR-EXE-009, ISS-04). */
export function ExecutionPage() {
  const queryClient = useQueryClient();
  const status = useQuery({ queryKey: ['execution-status'], queryFn: executionApi.status });
  const images = useQuery({ queryKey: ['sandbox-images'], queryFn: executionApi.images });
  const [form, setForm] = useState({ name: '', reference: '', purpose: 'BUILD', description: '' });
  const [hosts, setHosts] = useState<string | null>(null);
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['sandbox-images'] });
    queryClient.invalidateQueries({ queryKey: ['execution-status'] });
  };
  const register = useMutation({ mutationFn: () => executionApi.register(form), onSuccess: () => { setForm({ ...form, name: '', reference: '' }); refresh(); } });
  const toggle = useMutation({ mutationFn: (v: { id: string; active: boolean }) => executionApi.setActive(v.id, v.active), onSuccess: refresh });
  const saveHosts = useMutation({
    mutationFn: () => executionApi.setAllowlist((hosts ?? '').split('\n').map((h) => h.trim()).filter(Boolean)),
    onSuccess: () => { setHosts(null); refresh(); },
  });
  const imageError = register.error ?? toggle.error;
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Execution</Typography>
      {status.data && (
        <Alert severity={status.data.available ? 'success' : 'error'}>
          Execution host {status.data.available ? 'reachable' : 'not reachable'} · {status.data.registeredImages} image(s) registered ·
          egress proxy {status.data.egressProxyRegistered ? 'registered' : 'not registered'}
        </Alert>
      )}
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Sandbox images</Typography>
        <Typography color="text.secondary" gutterBottom>Only registered images run. Each is pinned to the digest the execution host reports.</Typography>
        {imageError ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(imageError)}</Alert> : null}
        <Table size="small" aria-label="Sandbox images">
          <TableHead>
            <TableRow>
              <TableCell>Name</TableCell>
              <TableCell>Purpose</TableCell>
              <TableCell>Reference</TableCell>
              <TableCell>Digest</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {images.data?.map((i) => (
              <TableRow key={i.id}>
                <TableCell>{i.name} {!i.active && <Chip size="small" label="inactive" />}</TableCell>
                <TableCell>{i.purpose}</TableCell>
                <TableCell>{i.reference}</TableCell>
                <TableCell sx={{ fontFamily: 'monospace' }}>{i.digest.slice(0, 19)}…</TableCell>
                <TableCell>
                  <Button size="small" onClick={() => toggle.mutate({ id: i.id, active: !i.active })}>{i.active ? 'Deactivate' : 'Activate'}</Button>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 2, flexWrap: 'wrap' }}>
          <TextField size="small" label="Name" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          <TextField size="small" label="Image reference" value={form.reference} onChange={(e) => setForm({ ...form, reference: e.target.value })} />
          <TextField size="small" select label="Purpose" value={form.purpose} onChange={(e) => setForm({ ...form, purpose: e.target.value })}>
            {['BUILD', 'TEST', 'RUNTIME', 'PROXY', 'TOOL'].map((p) => <MenuItem key={p} value={p}>{p}</MenuItem>)}
          </TextField>
          <Button variant="contained" disabled={!form.name || !form.reference || register.isPending} onClick={() => register.mutate()}>Register</Button>
        </Stack>
      </Paper>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Dependency download allowlist</Typography>
        <Typography color="text.secondary" gutterBottom>
          Sandboxes have no network. When hosts are listed here, they may download dependencies from these hosts only, through the egress proxy.
          A leading dot allows subdomains (e.g. .maven.org).
        </Typography>
        {saveHosts.error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(saveHosts.error)}</Alert> : null}
        <TextField fullWidth multiline minRows={4} label="One host per line" value={hosts ?? status.data?.allowlist.join('\n') ?? ''}
          onChange={(e) => setHosts(e.target.value)} />
        <Button sx={{ mt: 1 }} variant="contained" disabled={hosts === null || saveHosts.isPending} onClick={() => saveHosts.mutate()}>Save</Button>
      </Paper>
      <ScannerPanel />
    </Stack>
  );
}

/** Malware scanning of uploads (FR-DOC-005): ClamAV status and the acknowledgement for unscanned files. */
function ScannerPanel() {
  const queryClient = useQueryClient();
  const scanner = useQuery({ queryKey: ['intake-scanner'], queryFn: documentsApi.scanner });
  const save = useMutation({
    mutationFn: documentsApi.setScanner,
    onSuccess: (data) => queryClient.setQueryData(['intake-scanner'], data),
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Upload malware scanning</Typography>
      {scanner.error ? <Alert severity="error">{errorMessage(scanner.error)}</Alert> : null}
      {save.error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(save.error)}</Alert> : null}
      {scanner.data?.configured && <Alert severity="success">A ClamAV scanner is configured. Every upload is scanned.</Alert>}
      {scanner.data && !scanner.data.configured && (
        <Stack spacing={1}>
          <Alert severity={scanner.data.unscannedAcknowledged ? 'warning' : 'error'}>
            No malware scanner is configured (aisep.intake.clamav-host).{' '}
            {scanner.data.unscannedAcknowledged
              ? 'Uploads are accepted and marked "Not scanned".'
              : 'Uploads are refused until you accept unscanned files.'}
          </Alert>
          <Button variant="outlined" sx={{ alignSelf: 'flex-start' }} disabled={save.isPending}
            onClick={() => save.mutate(!scanner.data.unscannedAcknowledged)}>
            {scanner.data.unscannedAcknowledged ? 'Stop accepting unscanned uploads' : 'Accept unscanned uploads'}
          </Button>
        </Stack>
      )}
    </Paper>
  );
}
