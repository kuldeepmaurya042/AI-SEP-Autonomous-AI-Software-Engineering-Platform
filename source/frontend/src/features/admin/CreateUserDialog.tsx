import {
  Alert,
  Button,
  Checkbox,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  FormGroup,
  FormLabel,
  MenuItem,
  Radio,
  RadioGroup,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { adminApi, CAPABILITIES, type CapabilityKey, type Role } from '../../api/admin';
import { authApi } from '../../api/auth';
import { errorMessage } from '../auth/AuthCard';

const empty = { username: '', email: '', displayName: '', role: 'USER' as Role, mfaRequired: false };

/** Creates a user with initial capabilities; shows a temporary password once (FR-USR-004). */
export function CreateUserDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [form, setForm] = useState(empty);
  const [caps, setCaps] = useState<CapabilityKey[]>([]);
  const [delivery, setDelivery] = useState<'TEMPORARY_PASSWORD' | 'EMAIL_LINK'>('TEMPORARY_PASSWORD');
  const email = useQuery({ queryKey: ['reset-available'], queryFn: authApi.resetAvailable, enabled: open });
  const create = useMutation({
    mutationFn: () => adminApi.createUser({ ...form, capabilities: caps, credentialDelivery: delivery }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['admin-users'] }),
  });
  const close = () => {
    setForm(empty);
    setCaps([]);
    setDelivery('TEMPORARY_PASSWORD');
    create.reset();
    onClose();
  };
  const field = (name: 'username' | 'email' | 'displayName') => ({
    value: form[name],
    onChange: (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [name]: e.target.value }),
  });

  return (
    <Dialog open={open} onClose={close} fullWidth maxWidth="sm">
      <DialogTitle>New user</DialogTitle>
      {create.data ? (
        <>
          <DialogContent>
            <Stack spacing={2}>
              <Alert severity="success">Created {create.data.user.username}.</Alert>
              {create.data.temporaryPassword ? (
                <>
                  <Typography>
                    Give this temporary password to the user through a safe channel. It is shown only now, and the user
                    must change it at first sign-in.
                  </Typography>
                  <Typography component="code" role="group" aria-label="Temporary password" sx={{ fontFamily: 'monospace', fontSize: 18 }}>
                    {create.data.temporaryPassword}
                  </Typography>
                </>
              ) : (
                <Typography>An e-mail with a link to choose a password is on its way.</Typography>
              )}
            </Stack>
          </DialogContent>
          <DialogActions>
            <Button variant="contained" onClick={close}>Done</Button>
          </DialogActions>
        </>
      ) : (
        <>
          <DialogContent>
            <Stack spacing={2} sx={{ pt: 1 }}>
              {create.error ? <Alert severity="error">{errorMessage(create.error)}</Alert> : null}
              <TextField label="Username" {...field('username')} />
              <TextField label="E-mail" type="email" {...field('email')} />
              <TextField label="Display name" {...field('displayName')} />
              <TextField select label="Role" value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value as Role })}>
                <MenuItem value="USER">User</MenuItem>
                <MenuItem value="ADMIN">Administrator</MenuItem>
              </TextField>
              <FormGroup>
                <FormLabel>Agent capabilities</FormLabel>
                {CAPABILITIES.map((c) => (
                  <FormControlLabel
                    key={c.key}
                    label={`${c.label} (${c.flag})`}
                    control={
                      <Checkbox
                        checked={caps.includes(c.key)}
                        onChange={(e) => setCaps(e.target.checked ? [...caps, c.key] : caps.filter((x) => x !== c.key))}
                      />
                    }
                  />
                ))}
              </FormGroup>
              <FormControlLabel
                control={<Checkbox checked={form.mfaRequired} onChange={(e) => setForm({ ...form, mfaRequired: e.target.checked })} />}
                label="Require two-step verification"
              />
              <RadioGroup value={delivery} onChange={(e) => setDelivery(e.target.value as typeof delivery)}>
                <FormLabel>First password</FormLabel>
                <FormControlLabel value="TEMPORARY_PASSWORD" control={<Radio />} label="Show a temporary password" />
                <FormControlLabel
                  value="EMAIL_LINK"
                  control={<Radio />}
                  disabled={!email.data?.available}
                  label={email.data?.available ? 'E-mail a set-password link' : 'E-mail a link (e-mail is not configured)'}
                />
              </RadioGroup>
            </Stack>
          </DialogContent>
          <DialogActions>
            <Button onClick={close}>Cancel</Button>
            <Button variant="contained" onClick={() => create.mutate()}
              disabled={create.isPending || !form.username || !form.email || !form.displayName}>
              Create user
            </Button>
          </DialogActions>
        </>
      )}
    </Dialog>
  );
}
