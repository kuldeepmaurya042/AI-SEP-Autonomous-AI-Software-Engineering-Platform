import { Alert, CircularProgress, Stack, Typography } from '@mui/material';
import { useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';

export interface SystemInfo {
  product: string;
  version: string;
}

/** Shows the product name and version reported by the backend. */
export function SystemStatus() {
  const info = useQuery({
    queryKey: ['system', 'info'],
    queryFn: () => api<SystemInfo>('/api/v1/system/info'),
  });

  if (info.isPending) {
    return <CircularProgress aria-label="Loading system information" />;
  }
  if (info.isError) {
    return <Alert severity="error">The server could not be reached.</Alert>;
  }
  return (
    <Stack spacing={1}>
      <Typography variant="h5" component="h2">
        {info.data.product}
      </Typography>
      <Typography color="text.secondary">Version {info.data.version}</Typography>
    </Stack>
  );
}
