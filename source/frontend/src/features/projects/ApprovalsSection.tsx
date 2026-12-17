import {
  Alert,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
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
import { checkpointLabel, DELIVERABLE, governanceApi, type Approval } from '../../api/governance';
import type { Project } from '../../api/projects';
import { useSession } from '../auth/session';
import { errorMessage } from '../auth/AuthCard';

const DECISION_LABELS: Record<string, string> = {
  PENDING: 'Waiting for decision',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  CHANGES_REQUESTED: 'Changes requested',
  SUPERSEDED: 'Superseded',
};

/** Checkpoints and their decisions, plus destructive-operation authorizations (FR-APR, BR-20). */
export function ApprovalsSection({ project }: { project: Project }) {
  const session = useSession();
  const queryClient = useQueryClient();
  // The orchestration engine asks for checkpoints in the background, so the list refreshes itself.
  const approvals = useQuery({ queryKey: ['approvals', project.id], queryFn: () => governanceApi.approvals(project.id),
    refetchInterval: 10_000 });
  const authorizations = useQuery({ queryKey: ['authorizations', project.id], queryFn: () => governanceApi.authorizations(project.id) });
  const [deciding, setDeciding] = useState<Approval | null>(null);
  const canDecide = project.allowedOperations.includes('CHECKPOINT_DECIDE');
  const canApproveDestructive = project.allowedOperations.includes('DESTRUCTIVE_APPROVE');
  const isOwner = project.ownerId === session.data?.user.id;
  // The latest request per deliverable document, newest first.
  const deliverables: Approval[] = [];
  for (const a of approvals.data?.history ?? []) {
    if (a.checkpoint === DELIVERABLE && a.decision !== 'SUPERSEDED' && !deliverables.some((d) => d.artifactId === a.artifactId)) {
      deliverables.push(a);
    }
  }
  const decideAuthorization = useMutation({
    mutationFn: (v: { id: string; approve: boolean }) => governanceApi.decideAuthorization(v.id, v.approve),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['authorizations', project.id] }),
  });

  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h5" component="h2" gutterBottom>Approvals</Typography>
        <Typography color="text.secondary" gutterBottom>
          An approval applies only to the exact version decided; any later change needs a new approval.
        </Typography>
        {approvals.error ? <Alert severity="error">{errorMessage(approvals.error)}</Alert> : null}
        <Table size="small" aria-label="Checkpoints">
          <TableHead>
            <TableRow>
              <TableCell>Checkpoint</TableCell>
              <TableCell>Applies</TableCell>
              <TableCell>Status</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {approvals.data?.checkpoints.map((c) => (
              <TableRow key={c.checkpoint}>
                <TableCell>{checkpointLabel(c.checkpoint)}</TableCell>
                <TableCell>{c.required ? 'Yes' : 'No'}</TableCell>
                <TableCell>
                  {c.latest ? DECISION_LABELS[c.latest.decision] : 'Not requested yet'}
                  {c.latest?.decisionType === 'ADMIN_OVERRIDE' && <Chip size="small" label="Administrator override" sx={{ ml: 1 }} />}
                </TableCell>
                <TableCell>
                  {canDecide && c.latest?.decision === 'PENDING' && (
                    <Button size="small" variant="contained" onClick={() => setDeciding(c.latest)}>
                      {isOwner ? 'Decide' : 'Override'}
                    </Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Paper>

      {deliverables.length > 0 && (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h6" component="h3" gutterBottom>Document deliverables</Typography>
          <Table size="small" aria-label="Document deliverables">
            <TableHead>
              <TableRow><TableCell>Document</TableCell><TableCell>Status</TableCell><TableCell /></TableRow>
            </TableHead>
            <TableBody>
              {deliverables.map((a) => (
                <TableRow key={a.id}>
                  <TableCell>{a.summary}</TableCell>
                  <TableCell>{DECISION_LABELS[a.decision]}</TableCell>
                  <TableCell>
                    {canDecide && a.decision === 'PENDING' && (
                      <Button size="small" variant="contained" onClick={() => setDeciding(a)}>{isOwner ? 'Decide' : 'Override'}</Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </Paper>
      )}

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h3" gutterBottom>Destructive-operation authorizations</Typography>
        {decideAuthorization.error ? <Alert severity="error">{errorMessage(decideAuthorization.error)}</Alert> : null}
        {authorizations.data?.length === 0 && <Typography color="text.secondary">None requested.</Typography>}
        {!!authorizations.data?.length && (
          <Table size="small" aria-label="Authorizations">
            <TableHead>
              <TableRow>
                <TableCell>Operation</TableCell>
                <TableCell>Target</TableCell>
                <TableCell>Reason</TableCell>
                <TableCell>Status</TableCell>
                <TableCell />
              </TableRow>
            </TableHead>
            <TableBody>
              {authorizations.data.map((a) => (
                <TableRow key={a.id}>
                  <TableCell>{a.operation}</TableCell>
                  <TableCell>{a.target}</TableCell>
                  <TableCell>{a.reason}</TableCell>
                  <TableCell>{a.status}{a.expiresAt && a.status === 'APPROVED' ? ` until ${new Date(a.expiresAt).toLocaleString()}` : ''}</TableCell>
                  <TableCell>
                    {canApproveDestructive && a.status === 'REQUESTED' && (
                      <>
                        <Button size="small" onClick={() => decideAuthorization.mutate({ id: a.id, approve: true })}>Approve</Button>
                        <Button size="small" color="error" onClick={() => decideAuthorization.mutate({ id: a.id, approve: false })}>Reject</Button>
                      </>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </Paper>
      {deciding && <DecisionDialog approval={deciding} override={!isOwner} onClose={() => setDeciding(null)} />}
    </Stack>
  );
}

function DecisionDialog({ approval, override, onClose }: { approval: Approval; override: boolean; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [comment, setComment] = useState('');
  const decide = useMutation({
    mutationFn: (d: 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED') => governanceApi.decide(approval.id, d, comment),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['approvals', approval.projectId] });
      // A decision can move the project to another state (e.g. an approved baseline), which changes the allowed operations.
      queryClient.invalidateQueries({ queryKey: ['project', approval.projectId] });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="sm">
      <DialogTitle>{checkpointLabel(approval.checkpoint)}{override ? ' — administrator override' : ''}</DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          {decide.error ? <Alert severity="error">{errorMessage(decide.error)}</Alert> : null}
          <Typography>{approval.summary || 'No summary.'}</Typography>
          <Typography variant="body2" color="text.secondary">
            Version decided: <code>{approval.artifactHash.slice(0, 16)}…</code>
          </Typography>
          {override && <Alert severity="warning">You are not the Owner. Your decision is recorded as an administrator override and needs a justification.</Alert>}
          <TextField label={override ? 'Justification (required)' : 'Comment (required to reject or request changes)'}
            multiline minRows={3} value={comment} onChange={(e) => setComment(e.target.value)} />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button color="error" disabled={!comment.trim() || decide.isPending} onClick={() => decide.mutate('REJECTED')}>Reject</Button>
        <Button disabled={!comment.trim() || decide.isPending} onClick={() => decide.mutate('CHANGES_REQUESTED')}>Request changes</Button>
        <Button variant="contained" disabled={(override && !comment.trim()) || decide.isPending} onClick={() => decide.mutate('APPROVED')}>Approve</Button>
      </DialogActions>
    </Dialog>
  );
}
