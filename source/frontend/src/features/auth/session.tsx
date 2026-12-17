import { CircularProgress, Box } from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router';
import { ApiError } from '../../api/client';
import { authApi, routeForState, type SessionState, type SessionView } from '../../api/auth';

/** Current session; `null` when not signed in (401). */
export function useSession() {
  return useQuery<SessionView | null>({
    queryKey: ['me'],
    queryFn: async () => {
      try {
        return await authApi.me();
      } catch (e) {
        if (e instanceof ApiError && e.problem.status === 401) return null;
        throw e;
      }
    },
    retry: false,
  });
}

/**
 * Guards a route: signed-out users go to sign-in (or first-run setup), and a session that still
 * owes a step (password change, MFA) is sent to that step. The server enforces the same rules.
 */
export function RequireSession(props: { allow?: SessionState[]; children: ReactNode }) {
  const allow = props.allow ?? ['FULL'];
  const location = useLocation();
  const session = useSession();
  const setup = useQuery({ queryKey: ['setup-status'], queryFn: authApi.setupStatus, enabled: session.data === null });

  if (session.isPending || (session.data === null && setup.isPending)) {
    return (
      <Box sx={{ display: 'flex', justifyContent: 'center', mt: 8 }}>
        <CircularProgress aria-label="Loading" />
      </Box>
    );
  }
  if (!session.data) {
    if (setup.data?.setupRequired) return <Navigate to="/setup" replace />;
    return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  }
  if (!allow.includes(session.data.state)) return <Navigate to={routeForState(session.data.state)} replace />;
  return <>{props.children}</>;
}

/** Shows the children only to administrators; the server enforces the same rule on every request. */
export function RequireAdmin({ children }: { children: ReactNode }) {
  const session = useSession();
  if (session.data?.user.role !== 'ADMIN') return <Navigate to="/" replace />;
  return <>{children}</>;
}
