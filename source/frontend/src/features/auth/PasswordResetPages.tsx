import { Alert, Button, TextField } from '@mui/material';
import { useMutation } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { authApi } from '../../api/auth';
import { AuthCard } from './AuthCard';

export function ForgotPasswordPage() {
  const [email, setEmail] = useState('');
  const request = useMutation({ mutationFn: () => authApi.requestReset(email) });
  return (
    <AuthCard
      title="Reset your password"
      error={request.error}
      onSubmit={(e) => {
        e.preventDefault();
        request.mutate();
      }}
    >
      {request.data ? (
        <Alert severity="success">{request.data.message}</Alert>
      ) : (
        <>
          <TextField label="E-mail address" type="email" autoComplete="email" value={email}
            onChange={(e) => setEmail(e.target.value)} />
          <Button type="submit" variant="contained" disabled={request.isPending || !email}>
            Send reset link
          </Button>
        </>
      )}
    </AuthCard>
  );
}

export function ResetPasswordPage() {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const [password, setPassword] = useState('');
  const token = params.get('token') ?? '';
  const reset = useMutation({ mutationFn: () => authApi.reset(token, password), onSuccess: () => navigate('/login') });
  return (
    <AuthCard
      title="Choose a new password"
      error={reset.error}
      onSubmit={(e) => {
        e.preventDefault();
        reset.mutate();
      }}
    >
      <TextField label="New password" type="password" autoComplete="new-password" value={password}
        onChange={(e) => setPassword(e.target.value)} />
      <Button type="submit" variant="contained" disabled={reset.isPending || !password || !token}>
        Save password
      </Button>
    </AuthCard>
  );
}
