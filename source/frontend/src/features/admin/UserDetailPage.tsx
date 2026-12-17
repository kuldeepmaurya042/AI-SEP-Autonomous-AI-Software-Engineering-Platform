import {
  Alert,
  Button,
  Checkbox,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  FormControlLabel,
  List,
  ListItem,
  ListItemText,
  MenuItem,
  Paper,
  Stack,
  Switch,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { useParams } from 'react-router';
import { adminApi, CAPABILITIES, type AdminUser, type CapabilityKey, type Role } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';

type Confirm = { title: string; text: string; run: () => Promise<unknown> } | null;

/** One user: details, account actions, capabilities and activity (FR-USR-005..010, FR-PRM-001..002). */
export function UserDetailPage() {
  const { id = '' } = useParams();
  const queryClient = useQueryClient();
  const user = useQuery({ queryKey: ['admin-user', id], queryFn: () => adminApi.getUser(id) });
  const activity = useQuery({ queryKey: ['admin-user-activity', id], queryFn: () => adminApi.activity(id) });
  const [confirm, setConfirm] = useState<Confirm>(null);
  const [revoking, setRevoking] = useState<CapabilityKey | null>(null);
  const [reason, setReason] = useState('');
  const [secret, setSecret] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);

  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['admin-user', id] });
    queryClient.invalidateQueries({ queryKey: ['admin-user-activity', id] });
    queryClient.invalidateQueries({ queryKey: ['admin-users'] });
  };
  const run = useMutation({
    mutationFn: (fn: () => Promise<unknown>) => fn(),
    onSuccess: () => {
      setError(null);
      refresh();
    },
    onError: (e) => setError(e),
  });

  if (user.isPending) return <Typography>Loading…</Typography>;
  if (user.isError) return <Alert severity="error">{errorMessage(user.error)}</Alert>;
  const u = user.data.user;
  const ask = (title: string, text: string, fn: () => Promise<unknown>) => setConfirm({ title, text, run: fn });

  return (
    <Stack spacing={3}>
      <Typography variant="h4" component="h1">
        {u.displayName} <Typography component="span" color="text.secondary">({u.username})</Typography>
      </Typography>
      {error ? <Alert severity="error">{errorMessage(error)}</Alert> : null}

      <DetailsForm user={u} etag={user.data.etag} onSaved={refresh} />

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Account</Typography>
        <Typography>
          Status: {u.status === 'ACTIVE' ? 'Active' : 'Deactivated'}
          {u.adminLocked ? ' · locked by an administrator' : ''}
          {u.lockedUntil && new Date(u.lockedUntil) > new Date() ? ` · locked after failed sign-ins until ${new Date(u.lockedUntil).toLocaleString()}` : ''}
          {' · '}Two-step verification {u.mfaEnabled ? 'on' : 'off'}
        </Typography>
        <Stack direction="row" spacing={1} sx={{ mt: 2, flexWrap: 'wrap' }} useFlexGap>
          {u.status === 'ACTIVE' ? (
            <Button color="warning" variant="outlined" onClick={() => ask('Deactivate user?',
              'The user is signed out at once and their running jobs stop. History is kept.',
              () => adminApi.action(id, 'deactivate'))}>Deactivate</Button>
          ) : (
            <Button variant="outlined" onClick={() => run.mutate(() => adminApi.action(id, 'activate'))}>Activate</Button>
          )}
          {u.adminLocked || u.lockedUntil ? (
            <Button variant="outlined" onClick={() => run.mutate(() => adminApi.action(id, 'unlock'))}>Unlock</Button>
          ) : (
            <Button color="warning" variant="outlined" onClick={() => ask('Lock user?',
              'The user is signed out at once and cannot sign in until unlocked.',
              () => adminApi.action(id, 'lock'))}>Lock</Button>
          )}
          <Button variant="outlined" onClick={() => ask('Reset password?',
            'The current password stops working and the user is signed out. You will see a temporary password once.',
            async () => setSecret((await adminApi.resetPassword(id)).temporaryPassword))}>Reset password</Button>
          <Button variant="outlined" disabled={!u.mfaEnabled} onClick={() => ask('Reset two-step verification?',
            'The user is signed out and must set up two-step verification again if it is required.',
            () => adminApi.action(id, 'reset-mfa'))}>Reset two-step verification</Button>
        </Stack>
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Agent capabilities</Typography>
        <Typography variant="body2" color="text.secondary" gutterBottom>
          Each capability is granted independently. Revoking one stops the user's running work that needs it.
        </Typography>
        {CAPABILITIES.map((c) => {
          const held = u.capabilities.includes(c.key);
          return (
            <FormControlLabel
              key={c.key}
              sx={{ display: 'flex' }}
              label={`${c.label} (${c.flag})`}
              control={
                <Switch
                  checked={held}
                  onChange={() => {
                    if (held) {
                      setReason('');
                      setRevoking(c.key);
                    } else {
                      run.mutate(() => adminApi.grant(id, c.key));
                    }
                  }}
                />
              }
            />
          );
        })}
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Activity</Typography>
        {activity.data?.sections.map((s) => (
          <div key={s.key}>
            <Typography variant="subtitle1" component="h3">{s.label}</Typography>
            {s.items.length === 0 ? (
              <Typography variant="body2" color="text.secondary">Nothing yet.</Typography>
            ) : (
              <List dense aria-label={s.label}>
                {s.items.map((item, i) => (
                  <ListItem key={i} disableGutters>
                    <ListItemText primary={item.summary} secondary={new Date(item.at).toLocaleString()} />
                  </ListItem>
                ))}
              </List>
            )}
          </div>
        ))}
      </Paper>

      <Dialog open={!!confirm} onClose={() => setConfirm(null)}>
        <DialogTitle>{confirm?.title}</DialogTitle>
        <DialogContent>
          <DialogContentText>{confirm?.text}</DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setConfirm(null)}>Cancel</Button>
          <Button variant="contained" onClick={() => {
            if (confirm) run.mutate(confirm.run);
            setConfirm(null);
          }}>Confirm</Button>
        </DialogActions>
      </Dialog>

      <Dialog open={!!revoking} onClose={() => setRevoking(null)} fullWidth maxWidth="sm">
        <DialogTitle>Revoke {CAPABILITIES.find((c) => c.key === revoking)?.label}</DialogTitle>
        <DialogContent>
          <TextField label="Reason (required, recorded in the audit log)" fullWidth multiline minRows={2} sx={{ mt: 1 }}
            value={reason} onChange={(e) => setReason(e.target.value)} />
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setRevoking(null)}>Cancel</Button>
          <Button color="warning" variant="contained" disabled={!reason.trim()} onClick={() => {
            const cap = revoking;
            if (cap) run.mutate(() => adminApi.revoke(id, cap, reason.trim()));
            setRevoking(null);
          }}>Revoke</Button>
        </DialogActions>
      </Dialog>

      <Dialog open={!!secret} onClose={() => setSecret(null)}>
        <DialogTitle>Temporary password</DialogTitle>
        <DialogContent>
          <DialogContentText>Shown only now. The user must change it at the next sign-in.</DialogContentText>
          <Typography component="code" role="group" aria-label="Temporary password" sx={{ fontFamily: 'monospace', fontSize: 18 }}>
            {secret}
          </Typography>
        </DialogContent>
        <DialogActions>
          <Button variant="contained" onClick={() => setSecret(null)}>Done</Button>
        </DialogActions>
      </Dialog>
    </Stack>
  );
}

function DetailsForm({ user, etag, onSaved }: { user: AdminUser; etag: string; onSaved: () => void }) {
  const [form, setForm] = useState({ email: user.email, displayName: user.displayName, role: user.role, mfaRequired: user.mfaRequired });
  useEffect(() => {
    setForm({ email: user.email, displayName: user.displayName, role: user.role, mfaRequired: user.mfaRequired });
  }, [user]);
  const save = useMutation({ mutationFn: () => adminApi.updateUser(user.id, etag, form), onSuccess: onSaved });
  const dirty = form.email !== user.email || form.displayName !== user.displayName || form.role !== user.role
    || form.mfaRequired !== user.mfaRequired;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Details</Typography>
      <Stack spacing={2} sx={{ maxWidth: 480 }}>
        {save.error ? <Alert severity="error">{errorMessage(save.error)}</Alert> : null}
        <TextField label="E-mail" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
        <TextField label="Display name" value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} />
        <TextField select label="Role" value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value as Role })}>
          <MenuItem value="USER">User</MenuItem>
          <MenuItem value="ADMIN">Administrator</MenuItem>
        </TextField>
        <FormControlLabel
          control={<Checkbox checked={form.mfaRequired} onChange={(e) => setForm({ ...form, mfaRequired: e.target.checked })} />}
          label="Require two-step verification"
        />
        <div>
          <Button variant="contained" disabled={!dirty || save.isPending} onClick={() => save.mutate()}>Save changes</Button>
        </div>
      </Stack>
    </Paper>
  );
}
