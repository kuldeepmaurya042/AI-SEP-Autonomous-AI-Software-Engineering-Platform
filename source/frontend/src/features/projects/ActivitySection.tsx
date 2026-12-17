import {
  Alert,
  Box,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Link,
  MenuItem,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import Markdown from 'react-markdown';
import { AGENT_LABELS } from '../../api/ai';
import { AGENT_RUN_OPERATIONS, agentsApi, type AgentMessage, type AgentSession, type LiveEvent } from '../../api/agents';
import { jobsApi } from '../../api/jobs';
import type { Project } from '../../api/projects';
import { useProjectEvents } from '../../hooks/useProjectEvents';
import { errorMessage } from '../auth/AuthCard';
import {  } from './Unavailable';

const STATUS: Record<string, { label: string; color: 'default' | 'success' | 'warning' | 'error' | 'info' }> = {
  QUEUED: { label: 'Queued', color: 'info' },
  RUNNING: { label: 'Running', color: 'info' },
  COMPLETED: { label: 'Completed', color: 'success' },
  FAILED: { label: 'Failed', color: 'error' },
  CANCELLED: { label: 'Cancelled', color: 'default' },
  CANCELLED_PERMISSION: { label: 'Stopped: permission withdrawn', color: 'error' },
  PAUSED_BUDGET: { label: 'Paused: budget', color: 'warning' },
  BLOCKED_OPT_IN: { label: 'Blocked: cloud AI not approved', color: 'warning' },
  PAUSED_PROVIDER: { label: 'Paused: AI provider unavailable', color: 'warning' },
  STEP_LIMIT: { label: 'Step limit reached', color: 'warning' },
};

const ACTIVE = ['QUEUED', 'RUNNING'];

function StatusChip({ status }: { status: string }) {
  const s = STATUS[status] ?? { label: status, color: 'default' as const };
  return <Chip size="small" label={s.label} color={s.color} />;
}

/** Agent sessions of the project with live progress over SSE (FR-AI-007, -008, -013, FR-DSH-003). */
export function ActivitySection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const sessions = useQuery({ queryKey: ['agent-sessions', project.id], queryFn: () => agentsApi.sessions(project.id) });
  const [live, setLive] = useState<Record<string, string>>({});
  const [open, setOpen] = useState<AgentSession | null>(null);
  const [starting, setStarting] = useState(false);
  const connected = useProjectEvents(project.id, (event: LiveEvent) => {
    const sessionId = event.payload.sessionId as string | undefined;
    if (event.type === 'agent.text' && sessionId) {
      setLive((prev) => ({ ...prev, [sessionId]: ((prev[sessionId] ?? '') + String(event.payload.text)).slice(-4000) }));
    }
    if (['job.finished', 'agent.session', 'agent.turn', 'agent.tool', 'job.started'].includes(event.type)) {
      queryClient.invalidateQueries({ queryKey: ['agent-sessions', project.id] });
      if (sessionId) {
        queryClient.invalidateQueries({ queryKey: ['agent-messages', sessionId] });
        queryClient.invalidateQueries({ queryKey: ['agent-tools', sessionId] });
      }
    }
  });
  const roles = Object.entries(AGENT_RUN_OPERATIONS).filter(([, op]) => project.allowedOperations.includes(op)).map(([r]) => r);
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
        <Typography variant="h6" component="h3" sx={{ flexGrow: 1 }}>Agent sessions</Typography>
        <Chip size="small" variant="outlined" color={connected ? 'success' : 'default'} label={connected ? 'Live' : 'Not live'} />
        {roles.length > 0 && <Button variant="contained" onClick={() => setStarting(true)}>Start agent</Button>}
      </Box>
      {Object.entries(AGENT_RUN_OPERATIONS).filter(([, op]) => !project.allowedOperations.includes(op)).length > 0 && (
        <Box component="ul" aria-label="Agents you cannot start" sx={{ m: 0, mb: 1, pl: 3 }}>
          {Object.entries(AGENT_RUN_OPERATIONS).filter(([, op]) => !project.allowedOperations.includes(op)).map(([role, op]) => (
            <Typography component="li" variant="body2" color="text.secondary" key={role}>
              {role.charAt(0) + role.slice(1).toLowerCase().replaceAll('_', ' ')}: {project.unavailableOperations?.[op] ?? 'not available.'}
            </Typography>
          ))}
        </Box>
      )}
      {sessions.isError && <Alert severity="error">{errorMessage(sessions.error)}</Alert>}
      {sessions.data?.length === 0 && <Typography>No agent sessions yet.</Typography>}
      {!!sessions.data?.length && (
        <Table size="small" aria-label="Agent sessions">
          <TableHead>
            <TableRow>
              <TableCell>Agent</TableCell>
              <TableCell>Task</TableCell>
              <TableCell>Status</TableCell>
              <TableCell>Steps</TableCell>
              <TableCell>Started</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {sessions.data.map((s) => (
              <TableRow key={s.id}>
                <TableCell>{AGENT_LABELS[s.role] ?? s.role}</TableCell>
                <TableCell>
                  <Link component="button" onClick={() => setOpen(s)} sx={{ textAlign: 'left' }}>{s.goal.slice(0, 80)}</Link>
                  {ACTIVE.includes(s.status) && live[s.id] && (
                    <Typography variant="caption" component="div" color="text.secondary" data-testid={`live-${s.id}`}>
                      {(live[s.id] ?? '').slice(-200)}
                    </Typography>
                  )}
                </TableCell>
                <TableCell><StatusChip status={s.status} /></TableCell>
                <TableCell>{s.stepCount}</TableCell>
                <TableCell>{new Date(s.createdAt).toLocaleString()}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {starting && <StartDialog project={project} roles={roles} onClose={() => setStarting(false)} />}
      {open && <SessionDialog sessionId={open.id} live={live[open.id]} onClose={() => setOpen(null)} />}
    </Paper>
  );
}

function StartDialog({ project, roles, onClose }: { project: Project; roles: string[]; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [role, setRole] = useState(roles[0] ?? '');
  const [goal, setGoal] = useState('');
  const start = useMutation({
    mutationFn: () => agentsApi.start(project.id, role, goal.trim()),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['agent-sessions', project.id] });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="sm">
      <DialogTitle>Start an agent</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          {start.isError && <Alert severity="error">{errorMessage(start.error)}</Alert>}
          <TextField select label="Agent" value={role} onChange={(e) => setRole(e.target.value)}>
            {roles.map((r) => <MenuItem key={r} value={r}>{AGENT_LABELS[r] ?? r}</MenuItem>)}
          </TextField>
          <TextField label="Task" multiline minRows={4} value={goal} onChange={(e) => setGoal(e.target.value)}
            helperText="The agent works only through its tools, with your permissions in this project." />
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" disabled={!goal.trim() || start.isPending} onClick={() => start.mutate()}>Start</Button>
      </DialogActions>
    </Dialog>
  );
}

function Blocks({ message }: { message: AgentMessage }) {
  return (
    <Stack spacing={0.5}>
      {message.content.map((b, i) => {
        if (b.type === 'text') {
          // Model output is untrusted: Markdown without raw HTML (SEC-43).
          return <Box key={i} sx={{ '& p': { my: 0.5 } }}><Markdown skipHtml>{b.text}</Markdown></Box>;
        }
        if (b.type === 'tool_call') {
          return <Typography key={i} variant="body2"><Chip size="small" label="tool call" /> <code>{b.name}</code> {JSON.stringify(b.input)}</Typography>;
        }
        return (
          <Box key={i} component="pre" sx={{ whiteSpace: 'pre-wrap', m: 0, p: 1, bgcolor: 'action.hover', fontSize: 12, maxHeight: 200, overflow: 'auto' }}>
            {b.error ? 'Error: ' : ''}{b.content}
          </Box>
        );
      })}
    </Stack>
  );
}

function SessionDialog({ sessionId, live, onClose }: { sessionId: string; live?: string; onClose: () => void }) {
  const queryClient = useQueryClient();
  const session = useQuery({ queryKey: ['agent-session', sessionId], queryFn: () => agentsApi.session(sessionId), refetchInterval: 3000 });
  const messages = useQuery({ queryKey: ['agent-messages', sessionId], queryFn: () => agentsApi.messages(sessionId) });
  const tools = useQuery({ queryKey: ['agent-tools', sessionId], queryFn: () => agentsApi.toolCalls(sessionId) });
  const cancel = useMutation({
    mutationFn: () => agentsApi.cancel(sessionId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['agent-session', sessionId] }),
  });
  const resume = useMutation({
    mutationFn: (jobId: string) => jobsApi.resume(jobId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['agent-session', sessionId] }),
  });
  const s = session.data;
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>{s ? `${AGENT_LABELS[s.role] ?? s.role} session` : 'Agent session'}</DialogTitle>
      <DialogContent>
        {cancel.isError && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(cancel.error)}</Alert>}
        {resume.isError && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(resume.error)}</Alert>}
        {s && (
          <Stack direction="row" spacing={1} sx={{ mb: 1, alignItems: 'center', flexWrap: 'wrap' }}>
            <StatusChip status={s.status} />
            <Typography variant="body2">Definition v{s.definitionVersion} · {s.modelId} · {s.stepCount} steps</Typography>
            {s.contentScopes.map((c) => <Chip key={c} size="small" variant="outlined" label={c} />)}
          </Stack>
        )}
        {s?.detail && <Alert severity="info" sx={{ mb: 1 }}>{s.detail}</Alert>}
        {s && <Typography variant="body2" sx={{ mb: 2 }}><strong>Task:</strong> {s.goal}</Typography>}
        <Typography variant="subtitle1" component="h4">Conversation</Typography>
        <Stack spacing={1} sx={{ mb: 2 }}>
          {messages.data?.map((m) => (
            <Paper key={m.seq} variant="outlined" sx={{ p: 1, bgcolor: m.role === 'ASSISTANT' ? 'background.paper' : 'action.selected' }}>
              <Typography variant="caption">{m.role === 'ASSISTANT' ? 'Agent' : 'Platform'}</Typography>
              <Blocks message={m} />
            </Paper>
          ))}
          {s && ACTIVE.includes(s.status) && live && (
            <Paper variant="outlined" sx={{ p: 1 }} role="region" aria-label="Live output">
              <Typography variant="caption">Agent (streaming)</Typography>
              <Markdown skipHtml>{live}</Markdown>
            </Paper>
          )}
        </Stack>
        <Typography variant="subtitle1" component="h4">Tool calls</Typography>
        <Table size="small" aria-label="Tool calls">
          <TableHead>
            <TableRow>
              <TableCell>Tool</TableCell>
              <TableCell>Decision</TableCell>
              <TableCell>Result</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {tools.data?.map((t) => (
              <TableRow key={t.toolCallId}>
                <TableCell><code>{t.toolKey}</code></TableCell>
                <TableCell>
                  <Chip size="small" color={t.decision === 'ALLOWED' ? 'success' : 'error'} label={t.decision === 'ALLOWED' ? 'Allowed' : `Refused: ${t.denyReason}`} />
                </TableCell>
                <TableCell sx={{ maxWidth: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{t.result}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </DialogContent>
      <DialogActions>
        {s && s.status === 'PAUSED_PROVIDER' && s.jobId && (
          // Resuming repeats the interrupted turn once the provider is back (NFR-REL-02).
          <Button variant="contained" disabled={resume.isPending} onClick={() => resume.mutate(s.jobId as string)}>Resume session</Button>
        )}
        {s && ACTIVE.includes(s.status) && (
          <Button color="error" disabled={cancel.isPending} onClick={() => cancel.mutate()}>Cancel session</Button>
        )}
        <Button onClick={onClose}>Close</Button>
      </DialogActions>
    </Dialog>
  );
}
