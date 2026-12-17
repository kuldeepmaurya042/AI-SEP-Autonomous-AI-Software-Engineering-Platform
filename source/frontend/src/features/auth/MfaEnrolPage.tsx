import { Alert, Box, Button, List, ListItem, TextField, Typography } from '@mui/material';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import QRCode from 'qrcode';
import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import { authApi } from '../../api/auth';
import { AuthCard } from './AuthCard';

export function MfaEnrolPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [code, setCode] = useState('');
  const [qr, setQr] = useState<string>();
  const start = useMutation({ mutationFn: authApi.startEnrolment });
  const confirm = useMutation({
    mutationFn: () => authApi.confirmEnrolment(code),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['me'] }),
  });
  const startEnrolment = start.mutate;

  useEffect(() => {
    startEnrolment();
  }, [startEnrolment]);

  useEffect(() => {
    if (start.data) QRCode.toDataURL(start.data.otpauthUri, { margin: 1, width: 200 }).then(setQr);
  }, [start.data]);

  if (confirm.data) {
    return (
      <AuthCard title="Save your recovery codes">
        <Alert severity="warning">
          Each code works once if you lose your authenticator. They are shown only now — store them somewhere safe.
        </Alert>
        <List dense aria-label="Recovery codes">
          {confirm.data.recoveryCodes.map((c) => (
            <ListItem key={c} sx={{ fontFamily: 'monospace' }}>
              {c}
            </ListItem>
          ))}
        </List>
        <Button variant="contained" onClick={() => navigate('/', { replace: true })}>
          I have saved them
        </Button>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="Set up two-step verification"
      subtitle="Scan the code with an authenticator app, then enter the 6-digit code it shows."
      error={start.error ?? confirm.error}
      onSubmit={(e) => {
        e.preventDefault();
        confirm.mutate();
      }}
    >
      {qr && (
        <Box sx={{ textAlign: 'center' }}>
          <img src={qr} alt="QR code for your authenticator app" width={200} height={200} />
        </Box>
      )}
      {start.data && (
        <Typography variant="body2" color="text.secondary">
          Or enter this key manually: <code>{start.data.secret}</code>
        </Typography>
      )}
      <TextField label="6-digit code" value={code} onChange={(e) => setCode(e.target.value)} autoComplete="one-time-code" />
      <Button type="submit" variant="contained" disabled={!start.data || confirm.isPending || !code}>
        Turn on
      </Button>
    </AuthCard>
  );
}
