import {
  Alert,
  Autocomplete,
  Button,
  IconButton,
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
import { projectsApi, type DirectoryEntry, type Project, type ProjectRole } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const ROLE_LABELS: Record<ProjectRole, string> = { OWNER: 'Owner', CONTRIBUTOR: 'Contributor', VIEWER: 'Viewer' };

/** Members and their project roles; membership never grants a capability (FR-PRJ-002, BR-13). */
export function MembersSection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const manage = project.allowedOperations.includes('MEMBER_MANAGE');
  const members = useQuery({ queryKey: ['members', project.id], queryFn: () => projectsApi.members(project.id) });
  const [search, setSearch] = useState('');
  const [pick, setPick] = useState<DirectoryEntry | null>(null);
  const [role, setRole] = useState<ProjectRole>('CONTRIBUTOR');
  const directory = useQuery({ queryKey: ['directory', search], queryFn: () => projectsApi.directory(search),
    enabled: manage && search.trim().length >= 2 });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['members', project.id] });
  const add = useMutation({ mutationFn: () => projectsApi.addMember(project.id, pick!.id, role),
    onSuccess: () => { setPick(null); refresh(); } });
  const change = useMutation({ mutationFn: (v: { userId: string; role: ProjectRole }) => projectsApi.changeRole(project.id, v.userId, v.role),
    onSuccess: refresh });
  const remove = useMutation({ mutationFn: (userId: string) => projectsApi.removeMember(project.id, userId), onSuccess: refresh });
  const error = add.error ?? change.error ?? remove.error;

  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h5" component="h2" gutterBottom>Members</Typography>
      <Typography color="text.secondary" gutterBottom>
        A project role decides what you may do in this project. Running an agent also needs that agent's capability,
        which only an administrator grants.
      </Typography>
      {error ? <Alert severity="error" sx={{ mb: 2 }}>{errorMessage(error)}</Alert> : null}
      <UnavailableNote project={project} op="MEMBER_MANAGE" action="Managing members" />
      {manage && (
        <Stack direction="row" spacing={1} sx={{ my: 2 }}>
          <Autocomplete sx={{ minWidth: 280 }} options={directory.data ?? []} value={pick} onChange={(_, v) => setPick(v)}
            onInputChange={(_, v) => setSearch(v)} filterOptions={(o) => o}
            getOptionLabel={(o) => `${o.displayName} (${o.username})`} isOptionEqualToValue={(a, b) => a.id === b.id}
            renderInput={(params) => <TextField {...params} size="small" label="Add a person" />} />
          <TextField select size="small" label="Role" value={role} onChange={(e) => setRole(e.target.value as ProjectRole)}>
            <MenuItem value="CONTRIBUTOR">Contributor</MenuItem>
            <MenuItem value="VIEWER">Viewer</MenuItem>
          </TextField>
          <Button variant="contained" disabled={!pick || add.isPending} onClick={() => add.mutate()}>Add</Button>
        </Stack>
      )}
      <Table size="small" aria-label="Members">
        <TableHead>
          <TableRow>
            <TableCell>Name</TableCell>
            <TableCell>Role</TableCell>
            {manage && <TableCell />}
          </TableRow>
        </TableHead>
        <TableBody>
          {members.data?.map((m) => (
            <TableRow key={m.userId}>
              <TableCell>{m.displayName} ({m.username}){!m.active && ' · deactivated'}</TableCell>
              <TableCell>
                {manage && m.role !== 'OWNER' ? (
                  <TextField select size="small" value={m.role} aria-label={`Role of ${m.displayName}`}
                    onChange={(e) => change.mutate({ userId: m.userId, role: e.target.value as ProjectRole })}>
                    <MenuItem value="CONTRIBUTOR">Contributor</MenuItem>
                    <MenuItem value="VIEWER">Viewer</MenuItem>
                  </TextField>
                ) : ROLE_LABELS[m.role]}
              </TableCell>
              {manage && (
                <TableCell>
                  {m.role !== 'OWNER' && (
                    <IconButton aria-label={`Remove ${m.displayName}`} onClick={() => remove.mutate(m.userId)}>✕</IconButton>
                  )}
                </TableCell>
              )}
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Paper>
  );
}
