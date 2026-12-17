import { Button, TextField } from '@mui/material';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { authApi, routeForState } from '../../api/auth';
import { AuthCard } from './AuthCard';

export function PasswordChangePage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [repeat, setRepeat] = useState('');
  const change = useMutation({
    mutationFn: () => authApi.changePassword(current, next),
    onSuccess: (session) => {
      queryClient.setQueryData(['me'], session);
      navigate(routeForState(session.state), { replace: true });
    },
  });
  const mismatch = repeat.length > 0 && repeat !== next;
  return (
    <AuthCard
      title="Change your password"
      subtitle="Use at least 12 characters. Avoid common passwords and your username."
      error={change.error}
      onSubmit={(e) => {
        e.preventDefault();
        change.mutate();
      }}
    >
      <TextField label="Current password" type="password" autoComplete="current-password" value={current}
        onChange={(e) => setCurrent(e.target.value)} />
      <TextField label="New password" type="password" autoComplete="new-password" value={next}
        onChange={(e) => setNext(e.target.value)} />
      <TextField label="Repeat new password" type="password" autoComplete="new-password" value={repeat}
        onChange={(e) => setRepeat(e.target.value)} error={mismatch} helperText={mismatch ? 'The passwords differ.' : ' '} />
      <Button type="submit" variant="contained" disabled={change.isPending || !current || !next || repeat !== next}>
        Change password
      </Button>
    </AuthCard>
  );
}
