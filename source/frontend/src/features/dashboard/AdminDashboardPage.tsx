import { Alert, Box, Stack, Typography } from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { dashboardApi } from '../../api/dashboard';
import { errorMessage } from '../auth/AuthCard';
import { IndicatorCard } from './DashboardParts';

/** The administrator dashboard: twelve platform indicators (FR-DSH-001). */
export function AdminDashboardPage() {
  const data = useQuery({ queryKey: ['dashboard', 'admin'], queryFn: dashboardApi.admin, refetchInterval: 60_000 });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Administration dashboard</Typography>
      {data.isError && <Alert severity="error">{errorMessage(data.error)}</Alert>}
      {data.data && (
        <Typography variant="body2" color="text.secondary">Updated {new Date(data.data.generatedAt).toLocaleString()}</Typography>
      )}
      <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr', lg: '1fr 1fr 1fr' } }}>
        {data.data?.indicators.map((i) => <IndicatorCard key={i.key} indicator={i} />)}
      </Box>
    </Stack>
  );
}
