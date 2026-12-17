import { Alert, Box, Chip, Paper, Stack, Typography } from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { adminApi } from '../../api/admin';
import { dashboardApi } from '../../api/dashboard';
import { useSession } from '../auth/session';
import { errorMessage } from '../auth/AuthCard';
import { PanelCard } from '../dashboard/DashboardParts';
import { SystemStatus } from '../system/SystemStatus';

/** The user dashboard (FR-DSH-002): ten panels over the user's own projects, and the user's capabilities. */
export function HomePage() {
  const session = useSession();
  const access = useQuery({ queryKey: ['my-access'], queryFn: adminApi.myAccess });
  const dashboard = useQuery({ queryKey: ['dashboard', 'me'], queryFn: dashboardApi.me, refetchInterval: 60_000 });
  return (
    <Stack spacing={3}>
      <Typography variant="h4" component="h1">
        Welcome, {session.data?.user.displayName}
      </Typography>
      {dashboard.isError && <Alert severity="error">{errorMessage(dashboard.error)}</Alert>}
      <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' } }} aria-label="My dashboard" role="region">
        {dashboard.data?.panels.map((p) => <PanelCard key={p.key} panel={p} />)}
      </Box>
      <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby="my-capabilities">
        <Typography variant="h6" component="h2" id="my-capabilities" gutterBottom>
          Your agent capabilities
        </Typography>
        {access.data && access.data.capabilities.length === 0 && (
          <Typography color="text.secondary">
            None yet. You can use the built-in Orchestrator and Requirements Analyst; ask an administrator for more.
          </Typography>
        )}
        <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap' }} role="group" aria-label="Your capabilities">
          {access.data?.capabilities.map((c) => <Chip key={c.key} label={c.label} />)}
        </Stack>
      </Paper>
      <SystemStatus />
    </Stack>
  );
}
