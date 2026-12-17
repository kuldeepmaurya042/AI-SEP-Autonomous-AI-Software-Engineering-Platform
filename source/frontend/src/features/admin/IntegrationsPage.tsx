import { Alert, Button, Chip, Paper, Stack, Table, TableBody, TableCell, TableHead, TableRow, Typography } from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { settingsApi, type IntegrationView } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';

const statusLabel = { OK: 'Verified', FAILED: 'Failed', NOT_CONFIGURED: 'Not configured' } as const;
const statusColor = { OK: 'success', FAILED: 'error', NOT_CONFIGURED: 'default' } as const;

/**
 * Integrations and their Test connection action (FR-CFG-003). An integration is shown as verified only
 * after a successful test (BR-32); configuration is under Settings, AI and Security.
 */
export function IntegrationsPage() {
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: ['admin-integrations'], queryFn: settingsApi.integrations });
  const test = useMutation({
    mutationFn: settingsApi.test,
    onSuccess: (updated) => queryClient.setQueryData<IntegrationView[]>(['admin-integrations'],
      (old) => old?.map((i) => (i.name === updated.name ? updated : i))),
  });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Integrations</Typography>
      <Typography color="text.secondary">
        Test connection contacts the service with the stored settings. Repository connections (GitHub, GitLab) are tested
        per project under the project's Repository settings.
      </Typography>
      {list.isError ? <Alert severity="error">{errorMessage(list.error)}</Alert> : null}
      {test.error ? <Alert severity="error">{errorMessage(test.error)}</Alert> : null}
      <Paper variant="outlined">
        <Table aria-label="Integrations">
          <TableHead>
            <TableRow>
              <TableCell>Integration</TableCell>
              <TableCell>Configured</TableCell>
              <TableCell>Last test</TableCell>
              <TableCell>Action</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {list.data?.map((i) => (
              <TableRow key={i.name}>
                <TableCell>{i.title}</TableCell>
                <TableCell>{i.configured ? 'Yes' : 'No'}</TableCell>
                <TableCell>
                  {i.lastCheck ? (
                    <Stack spacing={0.5}>
                      <Chip size="small" color={statusColor[i.lastCheck.status]} label={statusLabel[i.lastCheck.status]} sx={{ alignSelf: 'flex-start' }} />
                      <Typography variant="body2">{i.lastCheck.detail}</Typography>
                      <Typography variant="caption" color="text.secondary">
                        {new Date(i.lastCheck.checkedAt).toLocaleString()} · {i.lastCheck.elapsedMillis} ms
                      </Typography>
                    </Stack>
                  ) : <Typography variant="body2" color="text.secondary">Never tested: not verified</Typography>}
                </TableCell>
                <TableCell>
                  <Button variant="outlined" onClick={() => test.mutate(i.name)}
                    disabled={test.isPending && test.variables === i.name} aria-label={`Test connection to ${i.title}`}>
                    {test.isPending && test.variables === i.name ? 'Testing…' : 'Test connection'}
                  </Button>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Paper>
    </Stack>
  );
}
