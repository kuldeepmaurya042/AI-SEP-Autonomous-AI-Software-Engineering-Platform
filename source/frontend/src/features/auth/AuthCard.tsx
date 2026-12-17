import { Alert, Box, Paper, Stack, Typography } from '@mui/material';
import type { FormEvent, ReactNode } from 'react';
import { ApiError } from '../../api/client';

/** Shared frame of the sign-in style pages: title, optional error, form body. */
export function AuthCard(props: {
  title: string;
  subtitle?: string;
  error?: unknown;
  onSubmit?: (event: FormEvent<HTMLFormElement>) => void;
  children: ReactNode;
}) {
  return (
    <Box sx={{ display: 'flex', justifyContent: 'center', mt: 6 }}>
      <Paper variant="outlined" sx={{ p: 4, width: '100%', maxWidth: 440 }}>
        <Stack
          component={props.onSubmit ? 'form' : 'div'}
          spacing={2}
          noValidate
          onSubmit={props.onSubmit}
        >
          <Typography variant="h5" component="h1">
            {props.title}
          </Typography>
          {props.subtitle && <Typography color="text.secondary">{props.subtitle}</Typography>}
          {props.error ? <Alert severity="error">{errorMessage(props.error)}</Alert> : null}
          {props.children}
        </Stack>
      </Paper>
    </Box>
  );
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return error.problem.detail ?? error.problem.code;
  return 'Something went wrong. Try again.';
}
