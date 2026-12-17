import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  FormControlLabel,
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
  TableSortLabel,
  TextField,
  Typography,
} from '@mui/material';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink } from 'react-router';
import { adminApi, CAPABILITIES, type UserQuery } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';
import { CreateUserDialog } from './CreateUserDialog';

const formatDate = (value: string | null) => (value ? new Date(value).toLocaleString() : 'Never');

/** Administrator's list of users: search, filters, sorting and paging (FR-USR-009). */
export function UsersPage() {
  const [query, setQuery] = useState<UserQuery>({ q: '', role: '', status: '', capability: '', page: 0, size: 20, sort: 'username,asc' });
  const [creating, setCreating] = useState(false);
  const users = useQuery({
    queryKey: ['admin-users', query],
    queryFn: () => adminApi.listUsers(query),
    placeholderData: keepPreviousData,
  });
  const update = (patch: Partial<UserQuery>) => setQuery((q) => ({ ...q, page: 0, ...patch }));
  const [sortField, sortDir] = query.sort.split(',');
  const sortable = (field: string, label: string) => (
    <TableSortLabel
      active={sortField === field}
      direction={sortField === field ? (sortDir as 'asc' | 'desc') : 'asc'}
      onClick={() => update({ sort: `${field},${sortField === field && sortDir === 'asc' ? 'desc' : 'asc'}` })}
    >
      {label}
    </TableSortLabel>
  );

  return (
    <Stack spacing={2}>
      <Box sx={{ display: 'flex', alignItems: 'center' }}>
        <Typography variant="h4" component="h1" sx={{ flexGrow: 1 }}>
          Users
        </Typography>
        <Button variant="contained" onClick={() => setCreating(true)}>
          New user
        </Button>
      </Box>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} sx={{ alignItems: { md: 'center' } }}>
        <TextField label="Search" size="small" value={query.q} onChange={(e) => update({ q: e.target.value })} />
        <TextField select label="Role" size="small" sx={{ minWidth: 130 }} value={query.role}
          onChange={(e) => update({ role: e.target.value as UserQuery['role'] })}>
          <MenuItem value="">Any role</MenuItem>
          <MenuItem value="ADMIN">Administrator</MenuItem>
          <MenuItem value="USER">User</MenuItem>
        </TextField>
        <TextField select label="Status" size="small" sx={{ minWidth: 130 }} value={query.status}
          onChange={(e) => update({ status: e.target.value as UserQuery['status'] })}>
          <MenuItem value="">Any status</MenuItem>
          <MenuItem value="ACTIVE">Active</MenuItem>
          <MenuItem value="DISABLED">Deactivated</MenuItem>
        </TextField>
        <TextField select label="Capability" size="small" sx={{ minWidth: 170 }} value={query.capability}
          onChange={(e) => update({ capability: e.target.value as UserQuery['capability'] })}>
          <MenuItem value="">Any capability</MenuItem>
          {CAPABILITIES.map((c) => (
            <MenuItem key={c.key} value={c.key}>{c.label}</MenuItem>
          ))}
        </TextField>
        <FormControlLabel
          control={<Checkbox checked={!!query.neverLoggedIn} onChange={(e) => update({ neverLoggedIn: e.target.checked })} />}
          label="Never signed in"
        />
      </Stack>
      {users.isError && <Alert severity="error">{errorMessage(users.error)}</Alert>}
      <TableContainer component={Paper} variant="outlined">
        <Table size="small" aria-label="Users">
          <TableHead>
            <TableRow>
              <TableCell>{sortable('username', 'Username')}</TableCell>
              <TableCell>{sortable('displayName', 'Name')}</TableCell>
              <TableCell>{sortable('role', 'Role')}</TableCell>
              <TableCell>{sortable('status', 'Status')}</TableCell>
              <TableCell>Capabilities</TableCell>
              <TableCell>{sortable('lastLoginAt', 'Last sign-in')}</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {users.data?.items.map((u) => (
              <TableRow key={u.id} hover>
                <TableCell>
                  <RouterLink to={`/admin/users/${u.id}`}>{u.username}</RouterLink>
                </TableCell>
                <TableCell>{u.displayName}</TableCell>
                <TableCell>{u.role === 'ADMIN' ? 'Administrator' : 'User'}</TableCell>
                <TableCell>
                  {u.status === 'ACTIVE' ? 'Active' : 'Deactivated'}
                  {u.adminLocked && <Chip size="small" label="Locked" color="warning" sx={{ ml: 1 }} />}
                </TableCell>
                <TableCell>
                  {u.capabilities.map((c) => (
                    <Chip key={c} size="small" label={CAPABILITIES.find((x) => x.key === c)?.label ?? c} sx={{ mr: 0.5 }} />
                  ))}
                </TableCell>
                <TableCell>{formatDate(u.lastLoginAt)}</TableCell>
              </TableRow>
            ))}
            {users.data && users.data.items.length === 0 && (
              <TableRow>
                <TableCell colSpan={6}>No users match these filters.</TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
        <TablePagination
          component="div"
          count={users.data?.total ?? 0}
          page={query.page}
          rowsPerPage={query.size}
          rowsPerPageOptions={[10, 20, 50, 100]}
          onPageChange={(_, page) => setQuery((q) => ({ ...q, page }))}
          onRowsPerPageChange={(e) => update({ size: Number(e.target.value) })}
        />
      </TableContainer>
      <CreateUserDialog open={creating} onClose={() => setCreating(false)} />
    </Stack>
  );
}
