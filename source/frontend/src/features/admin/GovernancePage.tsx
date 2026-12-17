import {
  Alert,
  Box,
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  Paper,
  Stack,
  Switch,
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
import { CHECKPOINT_LABELS, governanceApi, SCOPE_LABELS, type Checkpoint, type OptInRequest } from '../../api/governance';
import { errorMessage } from '../auth/AuthCard';

/** Administrator governance: opt-in requests, disclosures, approval policies (FR-AIG, FR-APR-004). */
export function GovernancePage() {
  const [tab, setTab] = useState(0);
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Governance</Typography>
      <Tabs value={tab} onChange={(_, v) => setTab(v)}>
        <Tab label="Cloud AI requests" />
        <Tab label="Disclosures" />
        <Tab label="Approval policies" />
      </Tabs>
      {tab === 0 && <OptInRequests />}
      {tab === 1 && <Disclosures />}
      {tab === 2 && <Policies />}
    </Stack>
  );
}

type Action = { kind: 'approve' | 'reject' | 'revoke'; request: OptInRequest };

function OptInRequests() {
  const requests = useQuery({ queryKey: ['optin-requests'], queryFn: () => governanceApi.optInRequests() });
  const [action, setAction] = useState<Action | null>(null);
  return (
    <Paper variant="outlined">
      {requests.error ? <Alert severity="error">{errorMessage(requests.error)}</Alert> : null}
      {requests.data?.length === 0 && <Typography sx={{ p: 2 }} color="text.secondary">No requests.</Typography>}
      {!!requests.data?.length && (
        <Table size="small" aria-label="Cloud AI requests">
          <TableHead>
            <TableRow>
              <TableCell>Project</TableCell>
              <TableCell>Scope</TableCell>
              <TableCell>Status</TableCell>
              <TableCell>Disclosure</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {requests.data.map((r) => (
              <TableRow key={r.id}>
                <TableCell>{r.projectName} ({r.projectKey})</TableCell>
                <TableCell>{SCOPE_LABELS[r.scope]}</TableCell>
                <TableCell>{r.status}</TableCell>
                <TableCell>v{r.disclosureVersion}</TableCell>
                <TableCell>
                  {r.status === 'REQUESTED' && (
                    <>
                      <Button size="small" onClick={() => setAction({ kind: 'approve', request: r })}>Review</Button>
                      <Button size="small" color="error" onClick={() => setAction({ kind: 'reject', request: r })}>Reject</Button>
                    </>
                  )}
                  {r.status === 'APPROVED' && (
                    <Button size="small" color="error" onClick={() => setAction({ kind: 'revoke', request: r })}>Revoke</Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {action && <ActionDialog action={action} onClose={() => setAction(null)} />}
    </Paper>
  );
}

function ActionDialog({ action, onClose }: { action: Action; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [comment, setComment] = useState('');
  const disclosures = useQuery({ queryKey: ['disclosures'], queryFn: governanceApi.disclosures, enabled: action.kind === 'approve' });
  const disclosure = disclosures.data?.find((d) => d.version === action.request.disclosureVersion);
  const run = useMutation({
    mutationFn: () =>
      action.kind === 'approve'
        ? governanceApi.approveOptIn(action.request.id, action.request.disclosureVersion, comment)
        : action.kind === 'reject'
          ? governanceApi.rejectOptIn(action.request.id, comment)
          : governanceApi.revokeOptIn(action.request.id, comment),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['optin-requests'] });
      onClose();
    },
  });
  const title = { approve: 'Review request', reject: 'Reject request', revoke: 'Revoke opt-in' }[action.kind];
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>{title}: {action.request.projectName}, {SCOPE_LABELS[action.request.scope]}</DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          {run.error ? <Alert severity="error">{errorMessage(run.error)}</Alert> : null}
          {action.kind === 'approve' && (
            <>
              <Typography variant="body2" color="text.secondary">
                The Owner accepted disclosure version {action.request.disclosureVersion}. Approving enables sending this content to the provider.
              </Typography>
              <Paper variant="outlined" sx={{ p: 2, maxHeight: 320, overflow: 'auto', whiteSpace: 'pre-wrap' }} role="region" aria-label="Disclosure">
                {disclosure?.text ?? 'Loading…'}
              </Paper>
            </>
          )}
          {action.kind === 'revoke' && <Alert severity="warning">Revoking stops AI work using this content at its next step.</Alert>}
          <TextField label={action.kind === 'approve' ? 'Comment (optional)' : 'Reason (required)'} multiline minRows={2}
            value={comment} onChange={(e) => setComment(e.target.value)} />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" color={action.kind === 'approve' ? 'primary' : 'error'}
          disabled={run.isPending || (action.kind !== 'approve' && !comment.trim()) || (action.kind === 'approve' && !disclosure)}
          onClick={() => run.mutate()}>
          {action.kind === 'approve' ? 'Approve' : action.kind === 'reject' ? 'Reject' : 'Revoke'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

function Disclosures() {
  const queryClient = useQueryClient();
  const disclosures = useQuery({ queryKey: ['disclosures'], queryFn: governanceApi.disclosures });
  const current = disclosures.data?.[0];
  const [text, setText] = useState<string | null>(null);
  const [mode, setMode] = useState<string | null>(null);
  const publish = useMutation({
    mutationFn: () => governanceApi.publishDisclosure(text ?? current?.text ?? '', mode ?? current?.providerMode ?? ''),
    onSuccess: () => {
      setText(null);
      setMode(null);
      queryClient.invalidateQueries({ queryKey: ['disclosures'] });
    },
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack spacing={2}>
        {publish.error ? <Alert severity="error">{errorMessage(publish.error)}</Alert> : null}
        {current && (
          <Typography color="text.secondary">
            Current: version {current.version}, published {new Date(current.publishedAt).toLocaleString()}. Publishing creates a new version; earlier versions stay as they were.
          </Typography>
        )}
        <TextField label="Provider mode" value={mode ?? current?.providerMode ?? ''} onChange={(e) => setMode(e.target.value)} />
        <TextField label="Disclosure text" multiline minRows={12} value={text ?? current?.text ?? ''} onChange={(e) => setText(e.target.value)} />
        <Box>
          <Button variant="contained" disabled={publish.isPending || (text === null && mode === null)} onClick={() => publish.mutate()}>
            Publish new version
          </Button>
        </Box>
      </Stack>
    </Paper>
  );
}

function Policies() {
  const queryClient = useQueryClient();
  const policies = useQuery({ queryKey: ['approval-policies'], queryFn: governanceApi.policies });
  const set = useMutation({
    mutationFn: (v: { checkpoint: Checkpoint; value: boolean }) => governanceApi.setPolicy(v.checkpoint, v.value),
    onSuccess: (data) => queryClient.setQueryData(['approval-policies'], data),
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography gutterBottom>
        Checkpoints switched on here apply to every project in both modes. In approval-based projects all checkpoints apply anyway.
      </Typography>
      {set.error ? <Alert severity="error">{errorMessage(set.error)}</Alert> : null}
      <Stack>
        {policies.data && (Object.keys(CHECKPOINT_LABELS) as Checkpoint[]).map((c) => (
          <FormControlLabel key={c} label={CHECKPOINT_LABELS[c] + (c === 'REQUIREMENT_BASELINE' ? ' (always required)' : '')}
            control={<Switch checked={policies.data[c]} disabled={c === 'REQUIREMENT_BASELINE'}
              onChange={(e) => set.mutate({ checkpoint: c, value: e.target.checked })} />} />
        ))}
      </Stack>
    </Paper>
  );
}
