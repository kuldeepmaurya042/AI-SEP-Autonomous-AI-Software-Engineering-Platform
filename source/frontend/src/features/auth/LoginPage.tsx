import { Button, Link, TextField } from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router';
import { authApi, routeForState } from '../../api/auth';
import { AuthCard } from './AuthCard';

export function LoginPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const resetAvailable = useQuery({ queryKey: ['reset-available'], queryFn: authApi.resetAvailable });
  const login = useMutation({
    mutationFn: () => authApi.login(username, password),
    onSuccess: (session) => {
      queryClient.setQueryData(['me'], session);
      navigate(routeForState(session.state), { replace: true });
    },
  });

  return (
    <AuthCard
      title="Sign in to AI-SEP"
      error={login.error}
      onSubmit={(e) => {
        e.preventDefault();
        login.mutate();
      }}
    >
      <TextField
        label="Username or e-mail"
        autoComplete="username"
        value={username}
        onChange={(e) => setUsername(e.target.value)}
        required
        autoFocus
      />
      <TextField
        label="Password"
        type="password"
        autoComplete="current-password"
        value={password}
        onChange={(e) => setPassword(e.target.value)}
        required
      />
      <Button type="submit" variant="contained" disabled={login.isPending || !username || !password}>
        Sign in
      </Button>
      {resetAvailable.data?.available && (
        <Link component={RouterLink} to="/password/forgot">
          Forgot your password?
        </Link>
      )}
    </AuthCard>
  );
}
