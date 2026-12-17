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
  FormLabel,
  MenuItem,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TablePagination,
  TableRow,
  TextField,
  Typography,
} from '@mui/material';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router';
import { projectsApi, STAGES, STATE_LABELS, type AutonomyMode, type RepositoryMode, type Stage } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { useSession } from '../auth/session';

const ROLE_LABELS: Record<string, string> = { OWNER: 'Owner', CONTRIBUTOR: 'Contributor', VIEWER: 'Viewer' };

/** The user's projects (all projects, read-only, for administrators) (FR-PRJ-003). */
export function ProjectsPage() {
  const session = useSession();
  const isAdmin = session.data?.user.role === 'ADMIN';
  const [q, setQ] = useState('');
  const [archived, setArchived] = useState(false);
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const projects = useQuery({
    queryKey: ['projects', q, archived, page],
    queryFn: () => projectsApi.list(q, archived, page, 20),
    placeholderData: keepPreviousData,
  });

  return (
    <Stack spacing={2}>
      <Box sx={{ display: 'flex', alignItems: 'center' }}>
        <Typography variant="h4" component="h1" sx={{ flexGrow: 1 }}>
          Projects
        </Typography>
        <Button variant="contained" onClick={() => setCreating(true)}>
          New project
        </Button>
      </Box>
      <IncomingTransfers />
      <Stack direction="row" spacing={2}>
        <TextField label="Search" size="small" value={q} onChange={(e) => { setQ(e.target.value); setPage(0); }} />
        <FormControlLabel label="Include archived"
          control={<Checkbox checked={archived} onChange={(e) => { setArchived(e.target.checked); setPage(0); }} />} />
      </Stack>
      {projects.error ? <Alert severity="error">{errorMessage(projects.error)}</Alert> : null}
      {projects.data && projects.data.total === 0 && (
        <Typography color="text.secondary">
          {isAdmin ? 'No projects yet.' : 'You are not a member of any project yet. Create one, or ask an Owner to add you.'}
        </Typography>
      )}
      {projects.data && projects.data.total > 0 && (
        <TableContainer component={Paper} variant="outlined">
          <Table size="small" aria-label="Projects">
            <TableHead>
              <TableRow>
                <TableCell>Key</TableCell>
                <TableCell>Name</TableCell>
                <TableCell>State</TableCell>
                <TableCell>Owner</TableCell>
                <TableCell>Your role</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {projects.data.items.map((p) => (
                <TableRow key={p.id} hover>
                  <TableCell>{p.key}</TableCell>
                  <TableCell><RouterLink to={`/projects/${p.id}`}>{p.name}</RouterLink></TableCell>
                  <TableCell>{STATE_LABELS[p.state] ?? p.state}</TableCell>
                  <TableCell>{p.ownerName}</TableCell>
                  <TableCell>{p.myRole ? ROLE_LABELS[p.myRole] : <Chip size="small" label="Administrator (read-only)" />}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <TablePagination component="div" count={projects.data.total} page={page} rowsPerPage={20}
            rowsPerPageOptions={[20]} onPageChange={(_, p) => setPage(p)} />
        </TableContainer>
      )}
      <CreateProjectDialog open={creating} onClose={() => setCreating(false)} />
    </Stack>
  );
}

function IncomingTransfers() {
  const queryClient = useQueryClient();
  const incoming = useQuery({ queryKey: ['incoming-transfers'], queryFn: projectsApi.incomingTransfers });
  const decide = useMutation({
    mutationFn: (v: { id: string; accept: boolean }) => projectsApi.decideTransfer(v.id, v.accept),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['incoming-transfers'] });
      queryClient.invalidateQueries({ queryKey: ['projects'] });
    },
  });
  if (!incoming.data?.length) return null;
  return (
    <Stack spacing={1}>
      {decide.error ? <Alert severity="error">{errorMessage(decide.error)}</Alert> : null}
      {incoming.data.map((t) => (
        <Alert key={t.id} severity="info" action={
          <>
            <Button color="inherit" size="small" onClick={() => decide.mutate({ id: t.id, accept: true })}>Accept</Button>
            <Button color="inherit" size="small" onClick={() => decide.mutate({ id: t.id, accept: false })}>Decline</Button>
          </>
        }>
          {t.fromName} offers you ownership of {t.projectName} ({t.projectKey}).
        </Alert>
      ))}
    </Stack>
  );
}

function CreateProjectDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const [key, setKey] = useState('');
  const [description, setDescription] = useState('');
  const [autonomyMode, setAutonomyMode] = useState<AutonomyMode>('APPROVAL_BASED');
  const [repositoryMode, setRepositoryMode] = useState<RepositoryMode>('LOCAL');
  const [scope, setScope] = useState<Stage[]>(STAGES.map((s) => s.key));
  const create = useMutation({
    mutationFn: () => projectsApi.create({ name, description, key: key || undefined, autonomyMode, targetScope: scope, repositoryMode }),
    onSuccess: (project) => {
      queryClient.invalidateQueries({ queryKey: ['projects'] });
      onClose();
      navigate(`/projects/${project.id}`);
    },
  });
  return (
    <Dialog open={open} onClose={onClose} fullWidth maxWidth="sm">
      <DialogTitle>New project</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          {create.error ? <Alert severity="error">{errorMessage(create.error)}</Alert> : null}
          <TextField label="Name" value={name} onChange={(e) => setName(e.target.value)} />
          <TextField label="Key (optional)" helperText="2–10 capital letters or digits, starting with a letter"
            value={key} onChange={(e) => setKey(e.target.value.toUpperCase())} />
          <TextField label="Description" multiline minRows={2} value={description} onChange={(e) => setDescription(e.target.value)} />
          <TextField select label="Autonomy mode" value={autonomyMode} onChange={(e) => setAutonomyMode(e.target.value as AutonomyMode)}
            helperText="Can be changed until the requirement baseline is approved">
            <MenuItem value="APPROVAL_BASED">Approval-based</MenuItem>
            <MenuItem value="AUTONOMOUS">Fully autonomous</MenuItem>
          </TextField>
          <TextField select label="Repository" value={repositoryMode} onChange={(e) => setRepositoryMode(e.target.value as RepositoryMode)}>
            <MenuItem value="LOCAL">Local Git workspace</MenuItem>
            <MenuItem value="GITHUB">GitHub</MenuItem>
            <MenuItem value="GITLAB">GitLab</MenuItem>
          </TextField>
          <FormGroup>
            <FormLabel>Target scope (requirements and baseline are always included)</FormLabel>
            {STAGES.map((s) => (
              <FormControlLabel key={s.key} label={s.label} control={
                <Checkbox checked={scope.includes(s.key)}
                  onChange={(e) => setScope(e.target.checked ? [...scope, s.key] : scope.filter((x) => x !== s.key))} />
              } />
            ))}
          </FormGroup>
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" disabled={!name.trim() || create.isPending} onClick={() => create.mutate()}>Create</Button>
      </DialogActions>
    </Dialog>
  );
}
