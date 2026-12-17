import { Alert, Button, TextField } from '@mui/material';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { authApi } from '../../api/auth';
import { AuthCard } from './AuthCard';

/** First-run page: creates the first administrator with the one-time token from the server console. */
export function SetupPage() {
  const navigate = useNavigate();
  const status = useQuery({ queryKey: ['setup-status'], queryFn: authApi.setupStatus });
  const [form, setForm] = useState({ token: '', username: '', email: '', displayName: '', password: '' });
  const setup = useMutation({ mutationFn: () => authApi.setup(form), onSuccess: () => navigate('/login') });
  const field = (name: keyof typeof form) => ({
    value: form[name],
    onChange: (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [name]: e.target.value }),
  });

  if (status.data && !status.data.setupRequired) {
    return (
      <AuthCard title="Setup is complete">
        <Alert severity="info">An administrator already exists.</Alert>
        <Button variant="contained" onClick={() => navigate('/login')}>
          Go to sign in
        </Button>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="Create the first administrator"
      subtitle="Paste the one-time setup token printed in the server log (also in <storage>/bootstrap/token)."
      error={setup.error}
      onSubmit={(e) => {
        e.preventDefault();
        setup.mutate();
      }}
    >
      <TextField label="Setup token" {...field('token')} />
      <TextField label="Username" autoComplete="username" {...field('username')} />
      <TextField label="E-mail" type="email" autoComplete="email" {...field('email')} />
      <TextField label="Display name" autoComplete="name" {...field('displayName')} />
      <TextField label="Password" type="password" autoComplete="new-password" {...field('password')} />
      <Button type="submit" variant="contained" disabled={setup.isPending || Object.values(form).some((v) => !v)}>
        Create administrator
      </Button>
    </AuthCard>
  );
}
