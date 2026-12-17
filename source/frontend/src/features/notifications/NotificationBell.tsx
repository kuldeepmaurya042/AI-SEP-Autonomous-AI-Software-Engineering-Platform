import { Badge, Box, Button, Divider, Link, List, ListItem, ListItemButton, ListItemText, Popover, Typography } from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router';
import { type Notification, notificationsApi } from '../../api/notifications';
import { useNotificationStream } from '../../hooks/useNotificationStream';

export function timeAgo(iso: string, now = Date.now()): string {
  const s = Math.max(0, Math.round((now - new Date(iso).getTime()) / 1000));
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  return new Date(iso).toLocaleDateString();
}

/** The notification centre in the top bar: unread count, the latest notifications, live updates (FR-DSH-004). */
export function NotificationBell() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const unread = useQuery({ queryKey: ['notifications', 'unread'], queryFn: notificationsApi.unread, refetchInterval: 60_000 });
  const latest = useQuery({ queryKey: ['notifications', 'latest'], queryFn: () => notificationsApi.list(false, 8), enabled: anchor !== null });
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ['notifications'] });
  useNotificationStream(true, refresh);
  const read = useMutation({ mutationFn: (id: string) => notificationsApi.read(id), onSuccess: refresh });
  const readAll = useMutation({ mutationFn: notificationsApi.readAll, onSuccess: refresh });
  const count = unread.data?.unreadCount ?? 0;
  const open = (n: Notification) => {
    if (!n.readAt) read.mutate(n.id);
    setAnchor(null);
    navigate(n.link);
  };
  return (
    <>
      <Button color="inherit" onClick={(e) => setAnchor(e.currentTarget)} aria-haspopup="dialog"
        aria-label={count > 0 ? `Notifications, ${count} unread` : 'Notifications'} sx={{ mr: 1 }}>
        <Badge color="error" badgeContent={count} max={99}>
          <Box component="span" sx={{ pr: count > 0 ? 1.5 : 0 }}>Notifications</Box>
        </Badge>
      </Button>
      <Popover open={anchor !== null} anchorEl={anchor} onClose={() => setAnchor(null)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }} transformOrigin={{ vertical: 'top', horizontal: 'right' }}
        slotProps={{ paper: { role: 'dialog', 'aria-label': 'Notifications', sx: { width: 380, maxWidth: '95vw' } } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', px: 2, py: 1 }}>
          <Typography variant="subtitle1" component="h2">Notifications</Typography>
          <Button size="small" onClick={() => readAll.mutate()} disabled={count === 0 || readAll.isPending}>Mark all read</Button>
        </Box>
        <Divider />
        {latest.data && latest.data.items.length === 0 && (
          <Typography sx={{ p: 2 }} color="text.secondary">No notifications yet.</Typography>
        )}
        <List dense disablePadding aria-label="Latest notifications">
          {latest.data?.items.map((n) => (
            <ListItem key={n.id} disablePadding>
            <ListItemButton onClick={() => open(n)} sx={{ alignItems: 'flex-start', bgcolor: n.readAt ? undefined : 'action.hover' }}>
              <ListItemText
                primary={<><Box component="span" sx={{ fontWeight: n.readAt ? 400 : 700 }}>{n.title}</Box>{!n.readAt && <Box component="span" sx={{ position: 'absolute', width: 1, height: 1, overflow: 'hidden', clip: 'rect(0 0 0 0)' }}> (unread)</Box>}</>}
                secondary={<>{n.body}<Box component="span" sx={{ display: 'block' }}>{timeAgo(n.createdAt)}</Box></>}
              />
            </ListItemButton>
            </ListItem>
          ))}
        </List>
        <Divider />
        <Box sx={{ p: 1.5, textAlign: 'center' }}>
          <Link component={RouterLink} to="/notifications" onClick={() => setAnchor(null)}>All notifications and e-mail settings</Link>
        </Box>
      </Popover>
    </>
  );
}
