import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  FormControlLabel,
  FormGroup,
  Link,
  Paper,
  Stack,
  Switch,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Link as RouterLink } from 'react-router';
import { notificationsApi } from '../../api/notifications';
import { errorMessage } from '../auth/AuthCard';
import { timeAgo } from './NotificationBell';

/** All notifications of the signed-in user, and the e-mail settings (FR-DSH-004). */
export function NotificationsPage() {
  const queryClient = useQueryClient();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const list = useQuery({ queryKey: ['notifications', 'page', unreadOnly], queryFn: () => notificationsApi.list(unreadOnly, 100) });
  const prefs = useQuery({ queryKey: ['notification-preferences'], queryFn: notificationsApi.preferences });
  const [emailEnabled, setEmailEnabled] = useState(false);
  const [types, setTypes] = useState<string[]>([]);
  const [message, setMessage] = useState<{ severity: 'success' | 'error'; text: string } | null>(null);
  useEffect(() => {
    if (prefs.data) {
      setEmailEnabled(prefs.data.emailEnabled);
      setTypes(prefs.data.types);
    }
  }, [prefs.data]);
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ['notifications'] });
  const read = useMutation({ mutationFn: (id: string) => notificationsApi.read(id), onSuccess: refresh });
  const readAll = useMutation({ mutationFn: notificationsApi.readAll, onSuccess: refresh });
  const save = useMutation({
    mutationFn: () => notificationsApi.savePreferences({ emailEnabled, types, version: prefs.data?.version ?? 0 }),
    onSuccess: (p) => {
      queryClient.setQueryData(['notification-preferences'], p);
      setMessage({ severity: 'success', text: 'E-mail settings saved.' });
    },
    onError: (e) => setMessage({ severity: 'error', text: errorMessage(e) }),
  });
  const toggle = (key: string) => setTypes(types.includes(key) ? types.filter((t) => t !== key) : [...types, key]);

  return (
    <Stack spacing={3}>
      <Typography variant="h4" component="h1">Notifications</Typography>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 1 }}>
          <Typography variant="h6" component="h2">
            {list.data ? `${list.data.unreadCount} unread` : 'Notifications'}
          </Typography>
          <Stack direction="row" spacing={1}>
            <FormControlLabel control={<Switch checked={unreadOnly} onChange={(e) => setUnreadOnly(e.target.checked)} />}
              label="Unread only" />
            <Button onClick={() => readAll.mutate()} disabled={!list.data || list.data.unreadCount === 0}>Mark all read</Button>
          </Stack>
        </Stack>
        {list.isError && <Alert severity="error">{errorMessage(list.error)}</Alert>}
        {list.data && list.data.items.length === 0 && <Typography color="text.secondary">Nothing here.</Typography>}
        <Box component="ul" aria-label="Notifications" sx={{ listStyle: 'none', p: 0, m: 0 }}>
          {list.data?.items.map((n) => (
            <Box component="li" key={n.id} sx={{ py: 1.5, borderTop: 1, borderColor: 'divider' }}>
              <Stack direction="row" spacing={1} sx={{ alignItems: 'baseline', flexWrap: 'wrap' }}>
                <Link component={RouterLink} to={n.link} onClick={() => !n.readAt && read.mutate(n.id)}
                  sx={{ fontWeight: n.readAt ? 400 : 700 }}>{n.title}</Link>
                <Chip size="small" label={n.typeLabel} variant="outlined" />
                {!n.readAt && <Chip size="small" label="Unread" color="primary" />}
                {n.emailStatus === 'SENT' && <Chip size="small" label="E-mailed" variant="outlined" />}
                {n.emailStatus === 'FAILED' && <Chip size="small" label="E-mail failed" color="warning" variant="outlined" />}
              </Stack>
              <Typography variant="body2">{n.body}</Typography>
              <Stack direction="row" spacing={2} sx={{ alignItems: 'center' }}>
                <Typography variant="caption" color="text.secondary">{timeAgo(n.createdAt)}</Typography>
                {!n.readAt && <Button size="small" onClick={() => read.mutate(n.id)}>Mark read</Button>}
              </Stack>
            </Box>
          ))}
        </Box>
      </Paper>

      <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby="email-settings">
        <Typography variant="h6" component="h2" id="email-settings" gutterBottom>E-mail notifications</Typography>
        {message && <Alert severity={message.severity} sx={{ mb: 2 }}>{message.text}</Alert>}
        {prefs.data && !prefs.data.emailAvailable && (
          <Alert severity="info" sx={{ mb: 2 }}>E-mail is not configured on this server; notifications appear here only.</Alert>
        )}
        {prefs.data && (
          <>
            <FormControlLabel control={<Switch checked={emailEnabled} onChange={(e) => setEmailEnabled(e.target.checked)}
              disabled={!prefs.data.emailAvailable} />} label="Also send notifications by e-mail" />
            <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
              Choose the kinds to e-mail. With none chosen, every kind is e-mailed.
            </Typography>
            <FormGroup role="group" aria-label="Kinds to e-mail" sx={{ ml: 1 }}>
              {prefs.data.availableTypes.map((t) => (
                <FormControlLabel key={t.key} label={t.label} control={
                  <Checkbox checked={types.includes(t.key)} onChange={() => toggle(t.key)} disabled={!emailEnabled} />} />
              ))}
            </FormGroup>
            <Button variant="contained" onClick={() => save.mutate()} disabled={save.isPending || !prefs.data.emailAvailable}
              sx={{ mt: 1 }}>Save e-mail settings</Button>
          </>
        )}
      </Paper>
    </Stack>
  );
}
