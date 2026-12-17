import { Button, TextField } from '@mui/material';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { authApi } from '../../api/auth';
import { AuthCard } from './AuthCard';

export function MfaVerifyPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [code, setCode] = useState('');
  const verify = useMutation({
    mutationFn: () => authApi.verifyMfa(code),
    onSuccess: (session) => {
      queryClient.setQueryData(['me'], session);
      navigate('/', { replace: true });
    },
  });
  return (
    <AuthCard
      title="Two-step verification"
      subtitle="Enter the 6-digit code from your authenticator app, or one of your recovery codes."
      error={verify.error}
      onSubmit={(e) => {
        e.preventDefault();
        verify.mutate();
      }}
    >
      <TextField
        label="Verification code"
        autoComplete="one-time-code"
        value={code}
        onChange={(e) => setCode(e.target.value)}
        autoFocus
      />
      <Button type="submit" variant="contained" disabled={verify.isPending || !code}>
        Verify
      </Button>
    </AuthCard>
  );
}
