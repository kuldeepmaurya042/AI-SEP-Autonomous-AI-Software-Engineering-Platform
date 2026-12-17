import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Checkbox,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  Link,
  MenuItem,
  Paper,
  Stack,
  Switch,
  Tab,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Tabs,
  TextField,
  Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { adminApi } from '../../api/admin';
import { AGENT_LABELS, aiApi, type AgentDefinitionSummary, type AgentVersion, type ModelCheck } from '../../api/ai';
import { projectsApi } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';

/** AI administration: provider, approved models, prices, agent definitions, budgets, usage (FR-AI-003..006, FR-AIU). */
export function AiPage() {
  const [tab, setTab] = useState(0);
  const status = useQuery({ queryKey: ['ai-status'], queryFn: aiApi.status });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">AI</Typography>
      {status.data && (
        <Alert severity={status.data.configured ? 'success' : 'warning'}>
          {status.data.configured
            ? `Provider ${status.data.provider} configured (${status.data.endpointHost}). Limits: ${status.data.requestsPerMinute} requests and ${status.data.outputTokensPerMinute} output tokens per minute; ${status.data.maxRetries} retries.`
            : 'No Anthropic API key is configured (environment variable AISEP_ANTHROPIC_API_KEY). Agents cannot run.'}
        </Alert>
      )}
      <Tabs value={tab} onChange={(_, v: number) => setTab(v)} aria-label="AI administration">
        <Tab label="Models" />
        <Tab label="Prices" />
        <Tab label="Agents" />
        <Tab label="Budgets" />
        <Tab label="Usage" />
      </Tabs>
      {tab === 0 && <Models />}
      {tab === 1 && <Prices />}
      {tab === 2 && <Agents />}
      {tab === 3 && <Budgets />}
      {tab === 4 && <Usage />}
    </Stack>
  );
}

function Models() {
  const queryClient = useQueryClient();
  const models = useQuery({ queryKey: ['ai-models'], queryFn: aiApi.models });
  const [modelId, setModelId] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [checkResult, setCheckResult] = useState<ModelCheck | null>(null);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['ai-models'] });
  const check = useMutation({ mutationFn: () => aiApi.checkModel(modelId.trim()), onSuccess: setCheckResult });
  const approve = useMutation({
    mutationFn: (validate: boolean) => aiApi.approveModel({ modelId: modelId.trim(), displayName, validate }),
    onSuccess: () => { setModelId(''); setDisplayName(''); setCheckResult(null); refresh(); },
  });
  const toggle = useMutation({
    mutationFn: (m: { modelId: string; active: boolean; contextWindow: number | null; maxOutputTokens: number | null }) =>
      aiApi.updateModel(m.modelId, { contextWindow: m.contextWindow, maxOutputTokens: m.maxOutputTokens, active: m.active }),
    onSuccess: refresh,
  });
  const revalidate = useMutation({ mutationFn: aiApi.revalidate, onSuccess: refresh });
  const error = check.error ?? approve.error ?? toggle.error ?? revalidate.error;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Approved models</Typography>
      <Typography color="text.secondary" gutterBottom>
        Agents may use only models in this list. Model identifiers are entered here, never built into the code.
      </Typography>
      {error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(error)}</Alert> : null}
      <Stack direction="row" spacing={1} sx={{ mb: 1 }}>
        <TextField size="small" label="Model identifier" value={modelId} onChange={(e) => { setModelId(e.target.value); setCheckResult(null); }} />
        <TextField size="small" label="Display name" value={displayName} onChange={(e) => setDisplayName(e.target.value)} />
        <Button disabled={!modelId.trim() || check.isPending} onClick={() => check.mutate()}>Check with provider</Button>
        <Button variant="contained" disabled={!modelId.trim() || approve.isPending} onClick={() => approve.mutate(true)}>Approve</Button>
        <Button disabled={!modelId.trim() || approve.isPending} onClick={() => approve.mutate(false)}>Approve without check</Button>
      </Stack>
      {checkResult && (
        <Alert severity={checkResult.valid ? 'success' : 'warning'} sx={{ mb: 1 }}>
          {checkResult.valid
            ? `${checkResult.displayName}: context ${checkResult.contextWindow ?? '?'} tokens, output up to ${checkResult.maxOutputTokens ?? '?'} tokens. ${checkResult.detail}`
            : checkResult.detail}
        </Alert>
      )}
      <Table size="small" aria-label="Approved models">
        <TableHead>
          <TableRow>
            <TableCell>Identifier</TableCell>
            <TableCell>Name</TableCell>
            <TableCell>Context</TableCell>
            <TableCell>Max output</TableCell>
            <TableCell>Checked</TableCell>
            <TableCell>Active</TableCell>
            <TableCell />
          </TableRow>
        </TableHead>
        <TableBody>
          {models.data?.map((m) => (
            <TableRow key={m.modelId}>
              <TableCell><code>{m.modelId}</code></TableCell>
              <TableCell>{m.displayName}</TableCell>
              <TableCell>{m.contextWindow ?? '—'}</TableCell>
              <TableCell>{m.maxOutputTokens ?? '—'}</TableCell>
              <TableCell title={m.validationDetail ?? undefined}>{m.validatedAt ? new Date(m.validatedAt).toLocaleDateString() : 'Not checked'}</TableCell>
              <TableCell>
                <Switch checked={m.active} slotProps={{ input: { 'aria-label': `Active ${m.modelId}` } }}
                  onChange={(e) => toggle.mutate({ modelId: m.modelId, active: e.target.checked, contextWindow: m.contextWindow, maxOutputTokens: m.maxOutputTokens })} />
              </TableCell>
              <TableCell><Button size="small" onClick={() => revalidate.mutate(m.modelId)}>Check again</Button></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {models.data?.length === 0 && <Typography sx={{ mt: 1 }} color="text.secondary">No models approved yet.</Typography>}
    </Paper>
  );
}

function Prices() {
  const queryClient = useQueryClient();
  const models = useQuery({ queryKey: ['ai-models'], queryFn: aiApi.models });
  const prices = useQuery({ queryKey: ['ai-prices'], queryFn: aiApi.prices });
  const empty = { modelId: '', currency: 'USD', input: '', output: '', cacheWrite: '', cacheRead: '', effectiveFrom: '' };
  const [form, setForm] = useState(empty);
  const add = useMutation({
    mutationFn: () => aiApi.addPrice({
      modelId: form.modelId, currency: form.currency, inputPerMtok: Number(form.input), outputPerMtok: Number(form.output),
      cacheWritePerMtok: Number(form.cacheWrite), cacheReadPerMtok: Number(form.cacheRead),
      effectiveFrom: form.effectiveFrom ? new Date(form.effectiveFrom).toISOString() : null,
    }),
    onSuccess: () => { setForm(empty); queryClient.invalidateQueries({ queryKey: ['ai-prices'] }); },
  });
  const field = (key: keyof typeof form, label: string) => (
    <TextField size="small" label={label} value={form[key]} onChange={(e) => setForm({ ...form, [key]: e.target.value })} sx={{ width: 130 }} />
  );
  const complete = form.modelId && form.input && form.output && form.cacheWrite && form.cacheRead;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Prices per million tokens</Typography>
      <Typography color="text.secondary" gutterBottom>
        Each call is costed with the price in force when it is made. Prices are never edited; add a new row with a later date.
      </Typography>
      {add.error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(add.error)}</Alert> : null}
      <Stack direction="row" spacing={1} sx={{ mb: 2, flexWrap: 'wrap', rowGap: 1 }}>
        <TextField select size="small" label="Model" value={form.modelId} onChange={(e) => setForm({ ...form, modelId: e.target.value })} sx={{ width: 220 }}>
          {models.data?.map((m) => <MenuItem key={m.modelId} value={m.modelId}>{m.modelId}</MenuItem>)}
        </TextField>
        {field('currency', 'Currency')}
        {field('input', 'Input')}
        {field('output', 'Output')}
        {field('cacheWrite', 'Cache write')}
        {field('cacheRead', 'Cache read')}
        <TextField size="small" type="datetime-local" label="Effective from" value={form.effectiveFrom}
          onChange={(e) => setForm({ ...form, effectiveFrom: e.target.value })} slotProps={{ inputLabel: { shrink: true } }} />
        <Button variant="contained" disabled={!complete || add.isPending} onClick={() => add.mutate()}>Add price</Button>
      </Stack>
      <Table size="small" aria-label="Prices">
        <TableHead>
          <TableRow>
            <TableCell>Model</TableCell>
            <TableCell>Effective from</TableCell>
            <TableCell>Input</TableCell>
            <TableCell>Output</TableCell>
            <TableCell>Cache write</TableCell>
            <TableCell>Cache read</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {prices.data?.map((p) => (
            <TableRow key={p.id}>
              <TableCell><code>{p.modelId}</code></TableCell>
              <TableCell>{new Date(p.effectiveFrom).toLocaleString()}</TableCell>
              <TableCell>{p.inputPerMtok} {p.currency}</TableCell>
              <TableCell>{p.outputPerMtok} {p.currency}</TableCell>
              <TableCell>{p.cacheWritePerMtok} {p.currency}</TableCell>
              <TableCell>{p.cacheReadPerMtok} {p.currency}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Paper>
  );
}

function Agents() {
  const agents = useQuery({ queryKey: ['ai-agents'], queryFn: aiApi.agents });
  const [open, setOpen] = useState<AgentDefinitionSummary | null>(null);
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Agent definitions</Typography>
      <Typography color="text.secondary" gutterBottom>
        Each change creates a new version; versions are never edited. Jobs record the version they ran with.
      </Typography>
      {agents.error ? <Alert severity="error">{errorMessage(agents.error)}</Alert> : null}
      <Table size="small" aria-label="Agent definitions">
        <TableHead>
          <TableRow>
            <TableCell>Agent</TableCell>
            <TableCell>Active version</TableCell>
            <TableCell>Model</TableCell>
            <TableCell />
          </TableRow>
        </TableHead>
        <TableBody>
          {agents.data?.map((a) => (
            <TableRow key={a.role}>
              <TableCell>{AGENT_LABELS[a.role] ?? a.role}</TableCell>
              <TableCell>v{a.activeVersion}</TableCell>
              <TableCell>{a.modelId ? <code>{a.modelId}</code> : <Chip size="small" color="warning" label="No model" />}</TableCell>
              <TableCell><Button size="small" onClick={() => setOpen(a)} aria-label={`Versions of ${AGENT_LABELS[a.role] ?? a.role}`}>Versions</Button></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {open && <AgentDialog agent={open} onClose={() => setOpen(null)} />}
    </Paper>
  );
}

function AgentDialog({ agent, onClose }: { agent: AgentDefinitionSummary; onClose: () => void }) {
  const queryClient = useQueryClient();
  const versions = useQuery({ queryKey: ['ai-versions', agent.role], queryFn: () => aiApi.versions(agent.role) });
  const models = useQuery({ queryKey: ['ai-models'], queryFn: aiApi.models });
  const [draft, setDraft] = useState<(AgentVersion & { activate: boolean; tools: string }) | null>(null);
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: ['ai-versions', agent.role] });
    queryClient.invalidateQueries({ queryKey: ['ai-agents'] });
  };
  const activate = useMutation({ mutationFn: (v: number) => aiApi.activate(agent.role, v), onSuccess: refresh });
  const rollback = useMutation({ mutationFn: () => aiApi.rollback(agent.role), onSuccess: refresh });
  const create = useMutation({
    mutationFn: () => aiApi.createVersion(agent.role, {
      systemPrompt: draft!.systemPrompt,
      allowedTools: draft!.tools.split(/[\s,]+/).filter(Boolean),
      modelId: draft!.modelId || null,
      maxSteps: draft!.maxSteps,
      maxOutputTokens: draft!.maxOutputTokens,
      turnTimeoutSeconds: draft!.turnTimeoutSeconds,
      notes: draft!.notes,
      activate: draft!.activate,
    }),
    onSuccess: () => { setDraft(null); refresh(); },
  });
  const error = activate.error ?? rollback.error ?? create.error;
  const startDraft = () => {
    const base = versions.data?.find((v) => v.active) ?? versions.data?.[0];
    if (base) setDraft({ ...base, notes: '', activate: true, tools: base.allowedTools.join(', ') });
  };
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>{AGENT_LABELS[agent.role] ?? agent.role}</DialogTitle>
      <DialogContent>
        {error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(error)}</Alert> : null}
        {!draft && (
          <>
            <Stack direction="row" spacing={1} sx={{ mb: 1 }}>
              <Button variant="contained" onClick={startDraft} disabled={!versions.data}>New version</Button>
              <Button onClick={() => rollback.mutate()}>Roll back</Button>
            </Stack>
            <Table size="small" aria-label="Versions">
              <TableHead>
                <TableRow>
                  <TableCell>Version</TableCell>
                  <TableCell>Model</TableCell>
                  <TableCell>Limits</TableCell>
                  <TableCell>Tools</TableCell>
                  <TableCell>Notes</TableCell>
                  <TableCell />
                </TableRow>
              </TableHead>
              <TableBody>
                {versions.data?.map((v) => (
                  <TableRow key={v.versionNo} selected={v.active}>
                    <TableCell>v{v.versionNo}{v.active ? ' (active)' : ''}</TableCell>
                    <TableCell>{v.modelId ?? '—'}</TableCell>
                    <TableCell>{v.maxSteps} steps · {v.maxOutputTokens} tokens · {v.turnTimeoutSeconds} s</TableCell>
                    <TableCell>{v.allowedTools.length}</TableCell>
                    <TableCell>{v.notes}</TableCell>
                    <TableCell>{!v.active && <Button size="small" onClick={() => activate.mutate(v.versionNo)}>Activate</Button>}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </>
        )}
        {draft && (
          <Stack spacing={2} sx={{ mt: 1 }}>
            <TextField select label="Model" value={draft.modelId ?? ''} onChange={(e) => setDraft({ ...draft, modelId: e.target.value || null })}>
              <MenuItem value="">No model</MenuItem>
              {models.data?.filter((m) => m.active).map((m) => <MenuItem key={m.modelId} value={m.modelId}>{m.modelId}</MenuItem>)}
            </TextField>
            <TextField label="System prompt" multiline minRows={6} value={draft.systemPrompt} onChange={(e) => setDraft({ ...draft, systemPrompt: e.target.value })} />
            <TextField label="Allowed tools" helperText="Tool keys separated by commas" value={draft.tools} onChange={(e) => setDraft({ ...draft, tools: e.target.value })} />
            <Stack direction="row" spacing={1}>
              <TextField type="number" label="Max steps" value={draft.maxSteps} onChange={(e) => setDraft({ ...draft, maxSteps: Number(e.target.value) })} />
              <TextField type="number" label="Max output tokens" value={draft.maxOutputTokens} onChange={(e) => setDraft({ ...draft, maxOutputTokens: Number(e.target.value) })} />
              <TextField type="number" label="Turn timeout (s)" value={draft.turnTimeoutSeconds} onChange={(e) => setDraft({ ...draft, turnTimeoutSeconds: Number(e.target.value) })} />
            </Stack>
            <TextField label="Notes" value={draft.notes} onChange={(e) => setDraft({ ...draft, notes: e.target.value })} />
            <FormControlLabel control={<Checkbox checked={draft.activate} onChange={(e) => setDraft({ ...draft, activate: e.target.checked })} />} label="Activate this version" />
          </Stack>
        )}
      </DialogContent>
      <DialogActions>
        {draft ? (
          <>
            <Button onClick={() => setDraft(null)}>Cancel</Button>
            <Button variant="contained" disabled={create.isPending} onClick={() => create.mutate()}>Save version</Button>
          </>
        ) : (
          <Button onClick={onClose}>Close</Button>
        )}
      </DialogActions>
    </Dialog>
  );
}

type Subject = { id: string; label: string };

function Budgets() {
  const queryClient = useQueryClient();
  const budgets = useQuery({ queryKey: ['ai-budgets'], queryFn: aiApi.budgets });
  const [scope, setScope] = useState<'USER' | 'PROJECT'>('USER');
  const [search, setSearch] = useState('');
  const [subject, setSubject] = useState<Subject | null>(null);
  const [limit, setLimit] = useState('');
  const [warn, setWarn] = useState('80');
  const options = useQuery({
    queryKey: ['budget-subjects', scope, search],
    queryFn: async (): Promise<Subject[]> => scope === 'USER'
      ? (await adminApi.listUsers({ q: search, page: 0, size: 20, sort: 'username' })).items.map((u) => ({ id: u.id, label: `${u.displayName} (${u.username})` }))
      : (await projectsApi.list(search, false, 0, 20)).items.map((p) => ({ id: p.id, label: `${p.name} (${p.key})` })),
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['ai-budgets'] });
  const save = useMutation({
    mutationFn: () => aiApi.setBudget(scope, subject!.id, Number(limit), Number(warn)),
    onSuccess: () => { setSubject(null); setLimit(''); refresh(); },
  });
  const remove = useMutation({ mutationFn: (b: { scope: string; subjectId: string }) => aiApi.removeBudget(b.scope, b.subjectId), onSuccess: refresh });
  const error = save.error ?? remove.error ?? budgets.error;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Monthly budgets</Typography>
      <Typography color="text.secondary" gutterBottom>
        Before each call the worst-case cost is reserved against the user's and the project's budget; a call that would exceed either is refused and the job pauses.
        Users and projects without a budget have no limit. Months are calendar months in UTC.
      </Typography>
      {error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(error)}</Alert> : null}
      <Stack direction="row" spacing={1} sx={{ mb: 2 }}>
        <TextField select size="small" label="For" value={scope} onChange={(e) => { setScope(e.target.value as 'USER' | 'PROJECT'); setSubject(null); }} sx={{ width: 120 }}>
          <MenuItem value="USER">User</MenuItem>
          <MenuItem value="PROJECT">Project</MenuItem>
        </TextField>
        <Autocomplete sx={{ width: 280 }} size="small" options={options.data ?? []} value={subject} getOptionLabel={(o) => o.label}
          isOptionEqualToValue={(a, b) => a.id === b.id} onChange={(_, v) => setSubject(v)} onInputChange={(_, v) => setSearch(v)}
          renderInput={(params) => <TextField {...params} label={scope === 'USER' ? 'User' : 'Project'} />} />
        <TextField size="small" label="Monthly limit (USD)" value={limit} onChange={(e) => setLimit(e.target.value)} />
        <TextField size="small" label="Warn at %" value={warn} onChange={(e) => setWarn(e.target.value)} sx={{ width: 100 }} />
        <Button variant="contained" disabled={!subject || limit === '' || save.isPending} onClick={() => save.mutate()}>Save budget</Button>
      </Stack>
      <Table size="small" aria-label="Budgets">
        <TableHead>
          <TableRow>
            <TableCell>For</TableCell>
            <TableCell>Limit</TableCell>
            <TableCell>Spent ({budgets.data?.[0]?.period ?? 'this month'})</TableCell>
            <TableCell>Reserved</TableCell>
            <TableCell>Warning</TableCell>
            <TableCell />
          </TableRow>
        </TableHead>
        <TableBody>
          {budgets.data?.map((b) => {
            const used = b.monthlyLimit > 0 ? (Number(b.spent) / Number(b.monthlyLimit)) * 100 : 100;
            return (
              <TableRow key={`${b.scope}-${b.subjectId}`}>
                <TableCell>{b.scope === 'USER' ? 'User' : 'Project'}: {b.subjectName}</TableCell>
                <TableCell>{b.monthlyLimit} USD</TableCell>
                <TableCell>
                  {Number(b.spent).toFixed(4)} USD{' '}
                  <Chip size="small" label={`${used.toFixed(0)}%`} color={used >= 100 ? 'error' : used >= b.warnPercent ? 'warning' : 'default'} />
                </TableCell>
                <TableCell>{Number(b.reserved).toFixed(4)} USD</TableCell>
                <TableCell>{b.warnPercent}%</TableCell>
                <TableCell><Button size="small" color="error" onClick={() => remove.mutate(b)}>Remove</Button></TableCell>
              </TableRow>
            );
          })}
        </TableBody>
      </Table>
      {budgets.data?.length === 0 && <Typography sx={{ mt: 1 }} color="text.secondary">No budgets set.</Typography>}
    </Paper>
  );
}

function Usage() {
  const [groupBy, setGroupBy] = useState('model');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const usage = useQuery({ queryKey: ['ai-usage', groupBy, from, to], queryFn: () => aiApi.usage(groupBy, from, to) });
  const total = usage.data?.reduce((s, t) => s + Number(t.cost), 0) ?? 0;
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" gutterBottom>Usage and cost</Typography>
      {usage.error ? <Alert severity="error">{errorMessage(usage.error)}</Alert> : null}
      <Stack direction="row" spacing={1} sx={{ mb: 2, alignItems: 'center' }}>
        <TextField select size="small" label="Group by" value={groupBy} onChange={(e) => setGroupBy(e.target.value)} sx={{ width: 140 }}>
          <MenuItem value="model">Model</MenuItem>
          <MenuItem value="agent">Agent</MenuItem>
          <MenuItem value="user">User</MenuItem>
          <MenuItem value="project">Project</MenuItem>
        </TextField>
        <TextField size="small" type="date" label="From" value={from} onChange={(e) => setFrom(e.target.value)} slotProps={{ inputLabel: { shrink: true } }} />
        <TextField size="small" type="date" label="To" value={to} onChange={(e) => setTo(e.target.value)} slotProps={{ inputLabel: { shrink: true } }} />
        <Link href={aiApi.exportUrl(from, to)}>Export CSV</Link>
        <Box sx={{ flexGrow: 1 }} />
        <Typography>Total: {total.toFixed(4)} USD</Typography>
      </Stack>
      <Table size="small" aria-label="Usage">
        <TableHead>
          <TableRow>
            <TableCell>{groupBy.charAt(0).toUpperCase() + groupBy.slice(1)}</TableCell>
            <TableCell>Calls</TableCell>
            <TableCell>Input tokens</TableCell>
            <TableCell>Output tokens</TableCell>
            <TableCell>Cache write</TableCell>
            <TableCell>Cache read</TableCell>
            <TableCell>Cost (USD)</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {usage.data?.map((t) => (
            <TableRow key={t.key}>
              <TableCell>{groupBy === 'agent' ? AGENT_LABELS[t.label] ?? t.label : t.label}</TableCell>
              <TableCell>{t.calls}</TableCell>
              <TableCell>{t.inputTokens}</TableCell>
              <TableCell>{t.outputTokens}</TableCell>
              <TableCell>{t.cacheWriteTokens}</TableCell>
              <TableCell>{t.cacheReadTokens}</TableCell>
              <TableCell>{Number(t.cost).toFixed(6)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {usage.data?.length === 0 && <Typography sx={{ mt: 1 }} color="text.secondary">No AI usage in this period.</Typography>}
    </Paper>
  );
}
