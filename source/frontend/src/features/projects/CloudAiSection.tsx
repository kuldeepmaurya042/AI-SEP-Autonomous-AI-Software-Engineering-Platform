import { Alert, Box, Button, Checkbox, Dialog, DialogActions, DialogContent, DialogTitle, FormControlLabel, Paper, Stack, Typography } from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { governanceApi, SCOPE_LABELS, type Scope } from '../../api/governance';
import type { Project } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const STATUS_LABELS: Record<string, string> = {
  NONE: 'Disabled',
  REQUESTED: 'Requested — waiting for an administrator',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  REVOKED: 'Revoked',
};

/** Cloud AI opt-in per scope; the Owner requests after reading the disclosure (FR-AIG-001..005). */
export function CloudAiSection({ project }: { project: Project }) {
  const optIns = useQuery({ queryKey: ['optins', project.id], queryFn: () => governanceApi.optIns(project.id) });
  const [requesting, setRequesting] = useState<Scope | null>(null);
  const canRequest = project.allowedOperations.includes('OPTIN_REQUEST');
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h5" component="h2" gutterBottom>Cloud AI</Typography>
      <Typography color="text.secondary" gutterBottom>
        No project content is sent to the AI provider unless the matching scope is approved by an administrator.
      </Typography>
      {optIns.error ? <Alert severity="error">{errorMessage(optIns.error)}</Alert> : null}
      <UnavailableNote project={project} op="OPTIN_REQUEST" action="Requesting cloud AI processing" />
      <Stack spacing={2} sx={{ mt: 2 }}>
        {optIns.data?.scopes.map((s) => (
          <Box key={s.scope} sx={{ display: 'flex', alignItems: 'center', gap: 2 }}>
            <Typography sx={{ minWidth: 220, fontWeight: 500 }}>{SCOPE_LABELS[s.scope]}</Typography>
            <Typography sx={{ flexGrow: 1 }}>
              {STATUS_LABELS[s.status]}{s.comment ? ` — ${s.comment}` : ''}
            </Typography>
            {canRequest && ['NONE', 'REJECTED', 'REVOKED'].includes(s.status) && (
              <Button variant="outlined" onClick={() => setRequesting(s.scope)}>Request</Button>
            )}
          </Box>
        ))}
      </Stack>
      {requesting && optIns.data && (
        <RequestDialog project={project} scope={requesting} disclosure={optIns.data.currentDisclosure} onClose={() => setRequesting(null)} />
      )}
    </Paper>
  );
}

function RequestDialog(props: { project: Project; scope: Scope; disclosure: { version: number; text: string; providerMode: string }; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [read, setRead] = useState(false);
  const request = useMutation({
    mutationFn: () => governanceApi.requestOptIn(props.project.id, props.scope, props.disclosure.version),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['optins', props.project.id] });
      props.onClose();
    },
  });
  return (
    <Dialog open onClose={props.onClose} fullWidth maxWidth="md">
      <DialogTitle>Request cloud AI processing: {SCOPE_LABELS[props.scope]}</DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          {request.error ? <Alert severity="error">{errorMessage(request.error)}</Alert> : null}
          <Typography variant="body2" color="text.secondary">Disclosure version {props.disclosure.version} · {props.disclosure.providerMode}</Typography>
          <Paper variant="outlined" sx={{ p: 2, maxHeight: 360, overflow: 'auto', whiteSpace: 'pre-wrap' }} role="region" aria-label="Disclosure">
            {props.disclosure.text}
          </Paper>
          <FormControlLabel label="I have read this disclosure" control={<Checkbox checked={read} onChange={(e) => setRead(e.target.checked)} />} />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={props.onClose}>Cancel</Button>
        <Button variant="contained" disabled={!read || request.isPending} onClick={() => request.mutate()}>Send request</Button>
      </DialogActions>
    </Dialog>
  );
}
