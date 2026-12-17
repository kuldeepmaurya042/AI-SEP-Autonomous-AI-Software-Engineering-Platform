import { Alert, Button, FormControlLabel, Paper, Radio, RadioGroup, Stack, TextField, Typography } from '@mui/material';
import { useState } from 'react';
import { securityApi } from '../../api/security';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { adminApi, keyRotationApi, type MfaEnforcement } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';

/** Organization-wide two-step verification rule (FR-AUTH-014). */
export function SecuritySettingsPage() {
  const queryClient = useQueryClient();
  const current = useQuery({ queryKey: ['mfa-enforcement'], queryFn: adminApi.getMfaEnforcement });
  const save = useMutation({
    mutationFn: adminApi.setMfaEnforcement,
    onSuccess: (data) => queryClient.setQueryData(['mfa-enforcement'], data),
  });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Security</Typography>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2">Two-step verification</Typography>
        <Typography variant="body2" color="text.secondary" gutterBottom>
          Users covered by the rule must set it up at their next sign-in.
        </Typography>
        {save.error ? <Alert severity="error">{errorMessage(save.error)}</Alert> : null}
        {current.data && (
          <RadioGroup
            aria-label="Two-step verification rule"
            value={current.data.enforcement}
            onChange={(e) => save.mutate(e.target.value as MfaEnforcement)}
          >
            <FormControlLabel value="NONE" control={<Radio />} label="Optional for everyone" />
            <FormControlLabel value="ADMINS" control={<Radio />} label="Required for administrators" />
            <FormControlLabel value="ALL" control={<Radio />} label="Required for everyone" />
          </RadioGroup>
        )}
      </Paper>
      <SonarQubePanel />
      <KeyRotationPanel />
    </Stack>
  );
}

/** The SonarQube server security testing reads (FR-SCN-003); the token is stored encrypted and never shown. */
function SonarQubePanel() {
  const queryClient = useQueryClient();
  const view = useQuery({ queryKey: ['sonarqube'], queryFn: securityApi.sonar });
  const [url, setUrl] = useState<string | null>(null);
  const [token, setToken] = useState('');
  const save = useMutation({
    mutationFn: () => securityApi.saveSonar(url ?? view.data?.baseUrl ?? '', token),
    onSuccess: (data) => { queryClient.setQueryData(['sonarqube'], data); setToken(''); },
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2">SonarQube</Typography>
      <Typography variant="body2" color="text.secondary" gutterBottom>
        {view.data?.configured ? `Configured (token ${view.data.tokenHint ?? ''}).` : 'Not configured: SonarQube results cannot be imported.'}
      </Typography>
      {save.error ? <Alert severity="error">{errorMessage(save.error)}</Alert> : null}
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
        <TextField size="small" label="Server URL" value={url ?? view.data?.baseUrl ?? ''} onChange={(e) => setUrl(e.target.value)} sx={{ minWidth: 300 }} />
        <TextField size="small" type="password" label="User token" value={token} onChange={(e) => setToken(e.target.value)}
          helperText={view.data?.configured ? 'Leave empty to keep the current token' : ''} />
        <Button variant="contained" onClick={() => save.mutate()} disabled={save.isPending}>Save</Button>
      </Stack>
    </Paper>
  );
}

/** Master-key rotation (SEC-22): re-encrypts stored credentials with the newest key while AI-SEP is in use. */
function KeyRotationPanel() {
  const queryClient = useQueryClient();
  const status = useQuery({ queryKey: ['key-rotation'], queryFn: keyRotationApi.status });
  const run = useMutation({ mutationFn: keyRotationApi.reencrypt, onSuccess: (data) => queryClient.setQueryData(['key-rotation'], data) });
  const s = status.data;
  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby="key-rotation">
      <Typography variant="h6" component="h2" id="key-rotation">Key rotation</Typography>
      <Typography variant="body2" color="text.secondary" gutterBottom>
        After a new key is appended to AISEP_MASTER_KEYS and AI-SEP restarted, re-encrypt the stored credentials; then the old
        key can be removed at the next restart (Administrator Manual).
      </Typography>
      {status.isError ? <Alert severity="error">{errorMessage(status.error)}</Alert> : null}
      {run.error ? <Alert severity="error">{errorMessage(run.error)}</Alert> : null}
      {s && (
        <Stack spacing={1}>
          <Typography>Newest key: v{s.currentKeyVersion}. {s.onOlderKey === 0 ? 'Every stored credential uses it.' : `${s.onOlderKey} stored credential(s) still use an older key.`}</Typography>
          <Typography variant="body2" component="ul" sx={{ m: 0 }}>
            {s.stores.map((st) => <li key={st.name}>{st.name}: {st.total} stored, {st.onOlderKey} on an older key</li>)}
          </Typography>
          <Button variant="contained" sx={{ alignSelf: 'flex-start' }} onClick={() => run.mutate()} disabled={run.isPending || s.onOlderKey === 0}>
            Re-encrypt with v{s.currentKeyVersion}
          </Button>
        </Stack>
      )}
    </Paper>
  );
}
