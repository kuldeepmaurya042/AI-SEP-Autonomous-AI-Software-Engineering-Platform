import {
  Alert,
  Autocomplete,
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  MenuItem,
  Paper,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { projectsApi, STAGES, type AutonomyMode, type DirectoryEntry, type Project } from '../../api/projects';
import { governanceApi } from '../../api/governance';
import { errorMessage } from '../auth/AuthCard';
import { ExecutionPanel } from './ExecutionPanel';

/** Details, lifecycle actions and ownership (FR-PRJ-005, -006, -008, -011). */
export function OverviewSection({ project, etag }: { project: Project; etag: string }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const can = (op: string) => project.allowedOperations.includes(op);
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['project', project.id] });
    queryClient.invalidateQueries({ queryKey: ['projects'] });
  };
  const [form, setForm] = useState({ name: project.name, description: project.description, autonomyMode: project.autonomyMode });
  const [dialog, setDialog] = useState<'transfer' | 'reassign' | 'delete' | null>(null);
  const save = useMutation({ mutationFn: () => projectsApi.update(project.id, etag, form), onSuccess: refresh });
  const lifecycle = useMutation({
    mutationFn: (action: 'archive' | 'restore') => (action === 'archive' ? projectsApi.archive(project.id) : projectsApi.restore(project.id)),
    onSuccess: refresh,
  });
  const preBaseline = ['DRAFT', 'ANALYSIS', 'CLARIFICATION', 'BASELINE_PENDING'].includes(project.state);
  const editable = can('PROJECT_UPDATE');

  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h5" component="h2" gutterBottom>Overview</Typography>
        {save.error ? <Alert severity="error" sx={{ mb: 2 }}>{errorMessage(save.error)}</Alert> : null}
        <Stack spacing={2} sx={{ maxWidth: 560 }}>
          <TextField label="Name" value={form.name} disabled={!editable} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          <TextField label="Description" multiline minRows={3} value={form.description} disabled={!editable}
            onChange={(e) => setForm({ ...form, description: e.target.value })} />
          <TextField select label="Autonomy mode" value={form.autonomyMode} disabled={!editable || !preBaseline}
            helperText={preBaseline ? 'Fixed once the requirement baseline is approved' : 'Fixed since the baseline; a change needs a new approval'}
            onChange={(e) => setForm({ ...form, autonomyMode: e.target.value as AutonomyMode })}>
            <MenuItem value="APPROVAL_BASED">Approval-based</MenuItem>
            <MenuItem value="AUTONOMOUS">Fully autonomous</MenuItem>
          </TextField>
          <Typography>Owner: {project.ownerName}</Typography>
          <Typography>
            Target scope: {project.settings.targetScope.map((s) => STAGES.find((x) => x.key === s)?.label ?? s).join(', ') || 'Requirements only'}
          </Typography>
          {editable && (
            <Button variant="contained" sx={{ alignSelf: 'flex-start' }} disabled={save.isPending} onClick={() => save.mutate()}>Save</Button>
          )}
        </Stack>
      </Paper>

      {can('PLAN_READ') && project.state !== 'ARCHIVED' && <ExecutionPanel project={project} />}

      {project.pendingTransfer && (
        <Alert severity="info">Ownership offered to a member; it completes when they accept.</Alert>
      )}
      {lifecycle.error ? <Alert severity="error">{errorMessage(lifecycle.error)}</Alert> : null}
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap' }}>
        {can('OWNERSHIP_TRANSFER_PROPOSE') && !project.pendingTransfer && (
          <Button variant="outlined" onClick={() => setDialog('transfer')}>Transfer ownership</Button>
        )}
        {can('OWNERSHIP_REASSIGN') && <Button variant="outlined" onClick={() => setDialog('reassign')}>Assign new Owner</Button>}
        {can('PROJECT_ARCHIVE') && project.state !== 'ARCHIVED' && (
          <Button variant="outlined" color="warning" onClick={() => lifecycle.mutate('archive')}>Archive</Button>
        )}
        {can('PROJECT_RESTORE') && project.state === 'ARCHIVED' && (
          <Button variant="outlined" onClick={() => lifecycle.mutate('restore')}>Restore</Button>
        )}
        {can('PROJECT_HARD_DELETE') && project.state === 'ARCHIVED' && (
          <Button variant="outlined" color="error" onClick={() => setDialog('delete')}>Delete permanently</Button>
        )}
      </Stack>

      <OwnerDialog open={dialog === 'transfer' || dialog === 'reassign'} mode={dialog === 'reassign' ? 'reassign' : 'transfer'}
        project={project} onClose={() => setDialog(null)} onDone={refresh} />
      <DeleteDialog open={dialog === 'delete'} project={project} onClose={() => setDialog(null)}
        onDeleted={() => { queryClient.invalidateQueries({ queryKey: ['projects'] }); navigate('/projects'); }} />
    </Stack>
  );
}

function OwnerDialog(props: { open: boolean; mode: 'transfer' | 'reassign'; project: Project; onClose: () => void; onDone: () => void }) {
  const [target, setTarget] = useState<DirectoryEntry | null>(null);
  const [justification, setJustification] = useState('');
  const members = useQuery({ queryKey: ['members', props.project.id], queryFn: () => projectsApi.members(props.project.id), enabled: props.open });
  const [search, setSearch] = useState('');
  const directory = useQuery({ queryKey: ['directory', search], queryFn: () => projectsApi.directory(search),
    enabled: props.open && props.mode === 'reassign' && search.trim().length >= 2 });
  const submit = useMutation({
    mutationFn: async (): Promise<void> => {
      if (props.mode === 'transfer') await projectsApi.proposeTransfer(props.project.id, target!.id);
      else await projectsApi.reassign(props.project.id, target!.id, justification);
    },
    onSuccess: () => { props.onDone(); props.onClose(); },
  });
  const options: DirectoryEntry[] = props.mode === 'transfer'
    ? (members.data ?? []).filter((m) => m.role !== 'OWNER' && m.active).map((m) => ({ id: m.userId, username: m.username, displayName: m.displayName }))
    : directory.data ?? [];
  return (
    <Dialog open={props.open} onClose={props.onClose} fullWidth maxWidth="sm">
      <DialogTitle>{props.mode === 'transfer' ? 'Transfer ownership' : 'Assign a new Owner'}</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          {submit.error ? <Alert severity="error">{errorMessage(submit.error)}</Alert> : null}
          <Autocomplete options={options} value={target} onChange={(_, v) => setTarget(v)}
            onInputChange={(_, v) => setSearch(v)}
            getOptionLabel={(o) => `${o.displayName} (${o.username})`} isOptionEqualToValue={(a, b) => a.id === b.id}
            renderInput={(params) => <TextField {...params} label={props.mode === 'transfer' ? 'Member' : 'User'} />} />
          {props.mode === 'reassign' && (
            <TextField label="Justification (required)" multiline minRows={2} value={justification}
              onChange={(e) => setJustification(e.target.value)} />
          )}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={props.onClose}>Cancel</Button>
        <Button variant="contained" disabled={!target || submit.isPending || (props.mode === 'reassign' && !justification.trim())}
          onClick={() => submit.mutate()}>
          {props.mode === 'transfer' ? 'Offer ownership' : 'Assign'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

function DeleteDialog(props: { open: boolean; project: Project; onClose: () => void; onDeleted: () => void }) {
  const [typed, setTyped] = useState('');
  const [reason, setReason] = useState('');
  // BR-20: a hard delete needs a destructive-operation authorization; an administrator requests and
  // approves it here as two recorded steps, then the delete uses it up.
  const remove = useMutation({
    mutationFn: async () => {
      const authorization = await governanceApi.requestAuthorization(props.project.id, 'PROJECT_HARD_DELETE', null, reason);
      await governanceApi.decideAuthorization(authorization.id, true);
      await projectsApi.remove(props.project.id);
    },
    onSuccess: props.onDeleted,
  });
  return (
    <Dialog open={props.open} onClose={props.onClose}>
      <DialogTitle>Delete {props.project.name} permanently?</DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          {remove.error ? <Alert severity="error">{errorMessage(remove.error)}</Alert> : null}
          <Typography>All project data and files are removed. The audit trail stays. Type the project key to confirm.</Typography>
          <TextField label="Reason (recorded)" value={reason} onChange={(e) => setReason(e.target.value)} />
          <TextField label="Project key" value={typed} onChange={(e) => setTyped(e.target.value)} />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={props.onClose}>Cancel</Button>
        <Button color="error" variant="contained" disabled={typed !== props.project.key || !reason.trim() || remove.isPending}
          onClick={() => remove.mutate()}>Delete</Button>
      </DialogActions>
    </Dialog>
  );
}
