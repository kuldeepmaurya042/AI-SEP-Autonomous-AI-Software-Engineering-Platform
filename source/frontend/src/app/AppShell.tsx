import { AppBar, Box, Button, Container, Link, Toolbar, Typography } from '@mui/material';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router';
import { authApi } from '../api/auth';
import { useSession } from '../features/auth/session';
import { NotificationBell } from '../features/notifications/NotificationBell';

/** Top bar and page frame shared by every screen. */
export function AppShell({ children }: { children: ReactNode }) {
  const session = useSession();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const logout = useMutation({
    mutationFn: authApi.logout,
    onSettled: () => {
      queryClient.clear();
      navigate('/login', { replace: true });
    },
  });
  const user = session.data?.user;
  return (
    <Box sx={{ minHeight: '100vh', bgcolor: 'background.default' }}>
      <AppBar position="static" elevation={0}>
        <Toolbar>
          <Typography variant="h6" component={RouterLink} to="/" sx={{ color: 'inherit', textDecoration: 'none', mr: 3 }}>
            AI-SEP
          </Typography>
          <Box component="nav" aria-label="Main" sx={{ flexGrow: 1 }}>
            {session.data?.state === 'FULL' && (
              <Button color="inherit" component={RouterLink} to="/projects">Projects</Button>
            )}
            {user?.role === 'ADMIN' && session.data?.state === 'FULL' && (
              <>
                <Button color="inherit" component={RouterLink} to="/admin">Dashboard</Button>
                <Button color="inherit" component={RouterLink} to="/admin/users">Users</Button>
                <Button color="inherit" component={RouterLink} to="/admin/audit">Audit</Button>
                <Button color="inherit" component={RouterLink} to="/admin/governance">Governance</Button>
                <Button color="inherit" component={RouterLink} to="/admin/ai">AI</Button>
                <Button color="inherit" component={RouterLink} to="/admin/execution">Execution</Button>
                <Button color="inherit" component={RouterLink} to="/admin/security">Security</Button>
                <Button color="inherit" component={RouterLink} to="/admin/settings">Settings</Button>
                <Button color="inherit" component={RouterLink} to="/admin/integrations">Integrations</Button>
                <Button color="inherit" component={RouterLink} to="/admin/document-templates">Templates</Button>
              </>
            )}
          </Box>
          {user && (
            <>
              {session.data?.state === 'FULL' && <NotificationBell />}
              <Typography sx={{ mr: 2 }}>
                {user.displayName} · {user.role === 'ADMIN' ? 'Administrator' : 'User'}
              </Typography>
              <Button color="inherit" onClick={() => logout.mutate()} disabled={logout.isPending}>
                Sign out
              </Button>
            </>
          )}
        </Toolbar>
      </AppBar>
      <Container component="main" sx={{ py: 4 }}>
        {children}
      </Container>
      <Box component="footer" sx={{ py: 2, textAlign: 'center' }}>
        <Link component={RouterLink} to="/about" variant="body2">About and licences</Link>
      </Box>
    </Box>
  );
}
