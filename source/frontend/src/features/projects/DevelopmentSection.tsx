import {
  Alert,
  Box,
  Breadcrumbs,
  Button,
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
import { Link as RouterLink } from 'react-router';
import { governanceApi } from '../../api/governance';
import type { Project } from '../../api/projects';
import {
  missingAuthorization,
  needsAuthorization,
  PROVIDER_LABELS,
  sourceApi,
  type RepositoryInfo,
  type RepositoryOption,
} from '../../api/source';
import { errorMessage } from '../auth/AuthCard';

const short = (sha: string | null | undefined) => (sha ? sha.slice(0, 10) : '—');
const SYNC_LABELS: Record<string, { label: string; color: 'default' | 'success' | 'warning' | 'error' | 'info' }> = {
  NOT_SYNCED: { label: 'Not synchronised', color: 'default' },
  SYNCING: { label: 'Synchronising…', color: 'info' },
  READY: { label: 'Ready', color: 'success' },
  FAILED: { label: 'Synchronisation failed', color: 'error' },
};

/** Requests a destructive-operation authorization for an operation and target (BR-20). */
function AuthorizationDialog({ project, operation, target, onClose }: {
  project: Project; operation: string; target: string; onClose: () => void;
}) {
  const [reason, setReason] = useState('');
  const request = useMutation({
    mutationFn: () => governanceApi.requestAuthorization(project.id, operation, target, reason),
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="sm">
      <DialogTitle>Authorization needed</DialogTitle>
      <DialogContent>
        {request.isSuccess ? (
          <Alert severity="success">
            Requested. The project owner approves it under <Link component={RouterLink} to={`/projects/${project.id}/approvals`}>Approvals</Link>;
            then try again. An authorization is used up by one operation.
          </Alert>
        ) : (
          <Stack spacing={2} sx={{ mt: 1 }}>
            <Typography variant="body2">
              <strong>{operation}</strong> on <strong>{target}</strong> is a destructive operation and needs an approved authorization.
            </Typography>
            <TextField label="Why is this needed?" value={reason} onChange={(e) => setReason(e.target.value)} multiline minRows={2}
              required slotProps={{ htmlInput: { maxLength: 2000 } }} />
            {request.error && <Alert severity="error">{errorMessage(request.error)}</Alert>}
          </Stack>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Close</Button>
        {!request.isSuccess && (
          <Button variant="contained" onClick={() => request.mutate()} disabled={!reason.trim() || request.isPending}>
            Request authorization
          </Button>
        )}
      </DialogActions>
    </Dialog>
  );
}

function ConnectionForm({ project, repo }: { project: Project; repo: RepositoryInfo }) {
  const queryClient = useQueryClient();
  const github = repo.provider === 'GITHUB';
  const [baseUrl, setBaseUrl] = useState(repo.baseUrl ?? (github ? 'https://github.com' : 'https://gitlab.com'));
  const [authType, setAuthType] = useState(repo.authType && repo.authType !== '' ? repo.authType : github ? 'GITHUB_APP' : 'GITLAB_TOKEN');
  const [appId, setAppId] = useState(repo.appId ?? '');
  const [installationId, setInstallationId] = useState(repo.installationId ?? '');
  const [secret, setSecret] = useState('');
  const [options, setOptions] = useState<RepositoryOption[] | null>(null);
  const [choice, setChoice] = useState('');
  const connect = useMutation({
    mutationFn: () => sourceApi.connect(project.id, { baseUrl, authType, appId, installationId, secret: secret || undefined }),
    onSuccess: async (r) => {
      setSecret('');
      setOptions(r.repositories);
      setChoice(r.repositories[0]?.ref ?? '');
      await queryClient.invalidateQueries({ queryKey: ['repository', project.id] });
    },
  });
  const link = useMutation({
    mutationFn: () => sourceApi.link(project.id, choice),
    onSuccess: async () => {
      setOptions(null);
      await queryClient.invalidateQueries({ queryKey: ['repository', project.id] });
    },
  });
  return (
    <Stack spacing={2}>
      <Typography variant="subtitle1" component="h3">Connection</Typography>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <TextField label="Server URL" value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} sx={{ minWidth: 260 }}
          helperText={github ? 'https://github.com or your GitHub Enterprise Server' : 'https://gitlab.com or your GitLab instance'} />
        <TextField select label="Authentication" value={authType} onChange={(e) => setAuthType(e.target.value)} sx={{ minWidth: 240 }}>
          {github
            ? [<MenuItem key="app" value="GITHUB_APP">GitHub App installation (preferred)</MenuItem>,
              <MenuItem key="pat" value="GITHUB_PAT">Fine-grained personal access token</MenuItem>]
            : <MenuItem value="GITLAB_TOKEN">Project or group access token</MenuItem>}
        </TextField>
      </Stack>
      {authType === 'GITHUB_APP' && (
        <Stack direction="row" spacing={2}>
          <TextField label="App ID" value={appId} onChange={(e) => setAppId(e.target.value)} />
          <TextField label="Installation ID" value={installationId} onChange={(e) => setInstallationId(e.target.value)} />
        </Stack>
      )}
      <TextField
        label={authType === 'GITHUB_APP' ? 'App private key (PEM)' : 'Access token'}
        value={secret}
        onChange={(e) => setSecret(e.target.value)}
        type={authType === 'GITHUB_APP' ? 'text' : 'password'}
        multiline={authType === 'GITHUB_APP'}
        minRows={authType === 'GITHUB_APP' ? 3 : undefined}
        autoComplete="off"
        helperText={repo.credentialHint
          ? `A credential is stored (${repo.credentialHint}); leave empty to keep it. It is never shown again.`
          : 'Stored encrypted on the server and never shown again.'}
      />
      <Box>
        <Button variant="contained" onClick={() => connect.mutate()} disabled={connect.isPending}>Check and save</Button>
      </Box>
      {connect.error && <Alert severity="error">{errorMessage(connect.error)}</Alert>}
      {options && (
        options.length === 0 ? (
          <Alert severity="warning">The credential works but reaches no repositories.</Alert>
        ) : (
          <Stack direction="row" spacing={2} sx={{ alignItems: 'center' }}>
            <TextField select label="Repository" value={choice} onChange={(e) => setChoice(e.target.value)} sx={{ minWidth: 300 }}>
              {options.map((o) => <MenuItem key={o.ref} value={o.ref}>{o.name}</MenuItem>)}
            </TextField>
            <Button variant="contained" onClick={() => link.mutate()} disabled={!choice || link.isPending}>Use this repository</Button>
          </Stack>
        )
      )}
      {link.error && <Alert severity="error">{errorMessage(link.error)}</Alert>}
    </Stack>
  );
}

function ImportForm({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const [kind, setKind] = useState<'ZIP' | 'ARCHIVE'>('ZIP');
  const [file, setFile] = useState<File | null>(null);
  const upload = useMutation({
    mutationFn: () => sourceApi.importArchive(project.id, kind, file as File),
    onSuccess: async () => {
      setFile(null);
      await queryClient.invalidateQueries({ queryKey: ['repository', project.id] });
      await queryClient.invalidateQueries({ queryKey: ['source', project.id] });
    },
  });
  return (
    <Stack spacing={2}>
      <Typography variant="subtitle1" component="h3">Import</Typography>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} sx={{ alignItems: { md: 'center' } }}>
        <TextField select label="What are you uploading?" value={kind} onChange={(e) => setKind(e.target.value as 'ZIP' | 'ARCHIVE')}
          sx={{ minWidth: 300 }}>
          <MenuItem value="ZIP">Source code as a ZIP (one new commit)</MenuItem>
          <MenuItem value="ARCHIVE">Repository with history (Git bundle or zipped repository)</MenuItem>
        </TextField>
        <Button variant="outlined" component="label">
          {file ? file.name : 'Choose file'}
          <input hidden type="file" aria-label="Archive file" accept={kind === 'ZIP' ? '.zip' : '.zip,.bundle'}
            onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
        </Button>
        <Button variant="contained" onClick={() => upload.mutate()} disabled={!file || upload.isPending}>Import</Button>
      </Stack>
      <Typography variant="body2" color="text.secondary">
        Archives are checked before anything is written: paths leaving the archive, links pointing outside it and archives that are
        too large or have too many files are refused.
      </Typography>
      {upload.isSuccess && (
        <Alert severity="success">Imported {upload.data.files} file(s) into {upload.data.branch} at {short(upload.data.commitSha)}.</Alert>
      )}
      {upload.error && <Alert severity="error">{errorMessage(upload.error)}</Alert>}
    </Stack>
  );
}

function RepositoryPanel({ project, repo }: { project: Project; repo: RepositoryInfo }) {
  const queryClient = useQueryClient();
  const ops = new Set(project.allowedOperations);
  const sync = useMutation({
    mutationFn: () => sourceApi.sync(project.id),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['repository', project.id] });
      await queryClient.invalidateQueries({ queryKey: ['source', project.id] });
    },
  });
  const s = SYNC_LABELS[repo.syncStatus] ?? { label: repo.syncStatus, color: 'default' as const };
  const remote = repo.provider !== 'LOCAL';
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Stack spacing={2}>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
          <Typography variant="h6" component="h3">{PROVIDER_LABELS[repo.provider]}</Typography>
          {repo.repository && repo.provider !== 'LOCAL' && (repo.webUrl
            ? <Link href={repo.webUrl} target="_blank" rel="noreferrer">{repo.repository}</Link>
            : <Typography>{repo.repository}</Typography>)}
          <Chip size="small" label={s.label} color={s.color} />
          {remote && <Chip size="small" variant="outlined" label={`Connection: ${repo.connectionStatus.toLowerCase()}`}
            color={repo.connectionStatus === 'VALID' ? 'success' : repo.connectionStatus === 'INVALID' ? 'error' : 'default'} />}
        </Stack>
        <Typography variant="body2" color="text.secondary">
          Default branch {repo.defaultBranch ?? '—'} · working copy on {repo.currentBranch ?? '—'} at {short(repo.headSha)}
          {repo.syncedAt ? ` · synchronised ${new Date(repo.syncedAt).toLocaleString()}` : ''} · feature branches start with{' '}
          <code>{repo.featureBranchPrefix}</code>
        </Typography>
        {repo.syncError && <Alert severity="error">{repo.syncError}</Alert>}
        {repo.connectionError && <Alert severity="warning">{repo.connectionError}</Alert>}
        <Stack direction="row" spacing={1}>
          {ops.has('REPO_CONFIGURE') && (repo.configured || repo.provider === 'LOCAL') && (
            <Button variant="outlined" onClick={() => sync.mutate()} disabled={sync.isPending || repo.syncStatus === 'SYNCING'}>
              {repo.provider === 'LOCAL' && !repo.configured ? 'Create empty repository' : 'Synchronise'}
            </Button>
          )}
          {repo.syncStatus === 'READY' && <Button href={sourceApi.archiveUrl(project.id, null)}>Download source (ZIP)</Button>}
        </Stack>
        {sync.error && <Alert severity="error">{errorMessage(sync.error)}</Alert>}
        {remote && ops.has('REPO_CONFIGURE') && <ConnectionForm project={project} repo={repo} />}
        {remote && !ops.has('REPO_CONFIGURE') && !repo.configured && (
          <Alert severity="info">The project owner connects the repository.</Alert>
        )}
        {repo.provider === 'LOCAL' && ops.has('REPO_IMPORT') && <ImportForm project={project} />}
      </Stack>
    </Paper>
  );
}

function FilesTab({ project, refs }: { project: Project; refs: string[] }) {
  const WORKING = '__working_copy__';
  const [selected, setSelected] = useState<string>(WORKING);
  const ref = selected === WORKING ? '' : selected;
  const [path, setPath] = useState('');
  const [file, setFile] = useState<string | null>(null);
  const listing = useQuery({
    queryKey: ['source', project.id, 'files', ref, path],
    queryFn: () => sourceApi.files(project.id, path, ref || null),
  });
  const content = useQuery({
    queryKey: ['source', project.id, 'content', ref, file],
    queryFn: () => sourceApi.content(project.id, file as string, ref || null),
    enabled: !!file,
  });
  const parts = path ? path.split('/') : [];
  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={2} sx={{ alignItems: 'center' }}>
        <TextField select size="small" label="Show" value={selected} onChange={(e) => { setSelected(e.target.value); setFile(null); }}
          sx={{ minWidth: 220 }}>
          <MenuItem value={WORKING}>Working copy</MenuItem>
          {refs.map((r) => <MenuItem key={r} value={r}>Branch {r}</MenuItem>)}
        </TextField>
        <Breadcrumbs aria-label="Folder">
          <Link component="button" onClick={() => { setPath(''); setFile(null); }}>root</Link>
          {parts.map((p, i) => (
            <Link key={i} component="button" onClick={() => { setPath(parts.slice(0, i + 1).join('/')); setFile(null); }}>{p}</Link>
          ))}
        </Breadcrumbs>
      </Stack>
      {listing.error && <Alert severity="error">{errorMessage(listing.error)}</Alert>}
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} sx={{ alignItems: 'flex-start' }}>
        <Table size="small" aria-label="Files" sx={{ maxWidth: { md: 360 } }}>
          <TableBody>
            {(listing.data?.entries ?? []).map((e) => (
              <TableRow key={e.path} hover selected={file === e.path}>
                <TableCell>
                  <Link component="button" onClick={() => (e.directory ? (setPath(e.path), setFile(null)) : setFile(e.path))}>
                    {e.directory ? `${e.name}/` : e.name}
                  </Link>
                </TableCell>
                <TableCell align="right">{e.directory ? '' : `${e.size} B`}</TableCell>
              </TableRow>
            ))}
            {listing.data?.entries.length === 0 && <TableRow><TableCell>Empty folder.</TableCell></TableRow>}
          </TableBody>
        </Table>
        {file && (
          <Paper variant="outlined" sx={{ p: 2, flex: 1, minWidth: 0 }}>
            <Typography variant="subtitle2" gutterBottom>{file}</Typography>
            {content.error && <Alert severity="warning">{errorMessage(content.error)}</Alert>}
            {content.data && (
              <Box component="pre" role="region" aria-label="File content" sx={{ m: 0, overflow: 'auto', maxHeight: 480, fontSize: 13, fontFamily: 'monospace' }}>
                {content.data.content}
              </Box>
            )}
          </Paper>
        )}
      </Stack>
    </Stack>
  );
}

function BranchesTab({ project, onAuthorization }: { project: Project; onAuthorization: (op: string, target: string) => void }) {
  const queryClient = useQueryClient();
  const ops = new Set(project.allowedOperations);
  const branches = useQuery({ queryKey: ['source', project.id, 'branches'], queryFn: () => sourceApi.branches(project.id) });
  const [message, setMessage] = useState<string | null>(null);
  const [force, setForce] = useState(false);
  const push = useMutation({
    mutationFn: (branch: string) => sourceApi.push(project.id, branch, force),
    onSuccess: async (r, branch) => {
      setMessage(`Pushed ${branch} (${r.status.toLowerCase().replace('_', ' ')}) at ${short(r.sha)}.`);
      await queryClient.invalidateQueries({ queryKey: ['source', project.id] });
    },
    onError: (e) => {
      const missing = missingAuthorization(e);
      if (missing) onAuthorization(missing.op, missing.target);
    },
  });
  const remove = useMutation({
    mutationFn: (branch: string) => sourceApi.deleteBranch(project.id, branch),
    onSuccess: async (_, branch) => {
      setMessage(`Deleted ${branch}.`);
      await queryClient.invalidateQueries({ queryKey: ['source', project.id] });
    },
    onError: (e) => {
      const missing = missingAuthorization(e);
      if (missing) onAuthorization(missing.op, missing.target);
    },
  });
  const error = push.error ?? remove.error;
  return (
    <Stack spacing={2}>
      {ops.has('GIT_PUSH_FEATURE') && (
        <FormControlLabel control={<Switch checked={force} onChange={(e) => setForce(e.target.checked)} />}
          label="Force push (rewrites history; needs an authorization)" />
      )}
      {message && <Alert severity="success" onClose={() => setMessage(null)}>{message}</Alert>}
      {error && !needsAuthorization(error) && <Alert severity="error">{errorMessage(error)}</Alert>}
      {branches.error && <Alert severity="error">{errorMessage(branches.error)}</Alert>}
      <Table size="small" aria-label="Branches">
        <TableHead>
          <TableRow><TableCell>Branch</TableCell><TableCell>Commit</TableCell><TableCell>Where</TableCell><TableCell /></TableRow>
        </TableHead>
        <TableBody>
          {(branches.data ?? []).map((b) => (
            <TableRow key={b.name}>
              <TableCell>
                {b.name}{' '}
                {b.defaultBranch && <Chip size="small" label="default" />}{' '}
                {b.protectedBranch && <Chip size="small" color="warning" label="protected" />}{' '}
                {b.feature && <Chip size="small" variant="outlined" label="feature" />}{' '}
                {b.current && <Chip size="small" color="info" label="checked out" />}
              </TableCell>
              <TableCell><code>{short(b.sha)}</code></TableCell>
              <TableCell>{[b.remote && 'repository', b.local && 'working copy'].filter(Boolean).join(', ')}</TableCell>
              <TableCell sx={{ whiteSpace: 'nowrap' }}>
                {ops.has('GIT_PUSH_FEATURE') && b.local && (
                  <Button size="small" onClick={() => push.mutate(b.name)} disabled={push.isPending}>Push</Button>
                )}
                {ops.has('GIT_BRANCH_DELETE') && b.remote && !b.defaultBranch && (
                  <Button size="small" color="error" onClick={() => remove.mutate(b.name)} disabled={remove.isPending}>Delete</Button>
                )}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </Stack>
  );
}

function HistoryTab({ project, refs, current }: { project: Project; refs: string[]; current: string | null }) {
  const [ref, setRef] = useState<string>(current ?? '');
  const commits = useQuery({
    queryKey: ['source', project.id, 'commits', ref],
    queryFn: () => sourceApi.commits(project.id, ref || null),
  });
  const [open, setOpen] = useState<string | null>(null);
  return (
    <Stack spacing={2}>
      <TextField select size="small" label="Branch" value={ref} onChange={(e) => setRef(e.target.value)} sx={{ maxWidth: 260 }}>
        {refs.map((r) => <MenuItem key={r} value={r}>{r}</MenuItem>)}
      </TextField>
      {commits.error && <Alert severity="error">{errorMessage(commits.error)}</Alert>}
      <Table size="small" aria-label="Commits">
        <TableHead><TableRow><TableCell>Commit</TableCell><TableCell>Message</TableCell><TableCell>Author</TableCell><TableCell>When</TableCell></TableRow></TableHead>
        <TableBody>
          {(commits.data ?? []).map((c) => (
            <TableRow key={c.sha} hover onClick={() => setOpen(open === c.sha ? null : c.sha)} sx={{ cursor: 'pointer' }}>
              <TableCell><code>{short(c.sha)}</code></TableCell>
              <TableCell sx={{ whiteSpace: 'pre-wrap' }}>{open === c.sha ? c.message : c.subject}</TableCell>
              <TableCell>{c.authorName}</TableCell>
              <TableCell>{new Date(c.time).toLocaleString()}</TableCell>
            </TableRow>
          ))}
          {commits.data?.length === 0 && <TableRow><TableCell colSpan={4}>No commits yet.</TableCell></TableRow>}
        </TableBody>
      </Table>
    </Stack>
  );
}

function ChangesTab({ project }: { project: Project }) {
  const status = useQuery({ queryKey: ['source', project.id, 'status'], queryFn: () => sourceApi.status(project.id) });
  return (
    <Stack spacing={1}>
      {status.error && <Alert severity="error">{errorMessage(status.error)}</Alert>}
      {status.data && (
        <>
          <Typography variant="body2">Working copy on {status.data.branch ?? '—'} at {short(status.data.headSha)}.</Typography>
          {status.data.changes.length === 0 ? <Typography color="text.secondary">No uncommitted changes.</Typography> : (
            <Table size="small" aria-label="Uncommitted changes">
              <TableBody>
                {status.data.changes.map((c) => (
                  <TableRow key={c.path}><TableCell>{c.path}</TableCell><TableCell>{c.change.toLowerCase()}</TableCell></TableRow>
                ))}
              </TableBody>
            </Table>
          )}
          <Typography variant="body2" color="text.secondary">Agents commit these changes on feature branches with the commit tool.</Typography>
        </>
      )}
    </Stack>
  );
}

function HistoryOfWorkTab({ project }: { project: Project }) {
  const prs = useQuery({ queryKey: ['source', project.id, 'prs'], queryFn: () => sourceApi.pullRequests(project.id) });
  const ops = useQuery({ queryKey: ['source', project.id, 'ops'], queryFn: () => sourceApi.operations(project.id) });
  return (
    <Stack spacing={3}>
      <Box>
        <Typography variant="subtitle1" component="h3" gutterBottom>Pull and merge requests</Typography>
        <Table size="small" aria-label="Pull requests">
          <TableBody>
            {(prs.data ?? []).map((p) => (
              <TableRow key={p.id}>
                <TableCell><Link href={p.url} target="_blank" rel="noreferrer">#{p.number}</Link></TableCell>
                <TableCell>{p.title}</TableCell>
                <TableCell>{p.sourceBranch} → {p.targetBranch}</TableCell>
                <TableCell>{new Date(p.createdAt).toLocaleString()}</TableCell>
              </TableRow>
            ))}
            {prs.data?.length === 0 && <TableRow><TableCell>None yet.</TableCell></TableRow>}
          </TableBody>
        </Table>
      </Box>
      <Box>
        <Typography variant="subtitle1" component="h3" gutterBottom>Repository operations</Typography>
        <Table size="small" aria-label="Repository operations">
          <TableHead><TableRow><TableCell>When</TableCell><TableCell>Operation</TableCell><TableCell>Branch</TableCell><TableCell>Commit</TableCell>
            <TableCell>Result</TableCell><TableCell>Detail</TableCell></TableRow></TableHead>
          <TableBody>
            {(ops.data ?? []).map((o) => (
              <TableRow key={o.id}>
                <TableCell>{new Date(o.createdAt).toLocaleString()}</TableCell>
                <TableCell>{o.operation.replace('SCM_', '').toLowerCase().replaceAll('_', ' ')}</TableCell>
                <TableCell>{o.branch ?? ''}</TableCell>
                <TableCell><code>{o.commitSha ? short(o.commitSha) : ''}</code></TableCell>
                <TableCell><Chip size="small" label={o.result.toLowerCase()}
                  color={o.result === 'SUCCESS' ? 'success' : o.result === 'DENIED' ? 'warning' : 'error'} /></TableCell>
                <TableCell>{o.detail}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Box>
    </Stack>
  );
}

/** Development: the project's repository, files, branches, history and repository operations (FR-SCM-*). */
export function DevelopmentSection({ project }: { project: Project }) {
  const [tab, setTab] = useState(0);
  const [authorization, setAuthorization] = useState<{ op: string; target: string } | null>(null);
  const repo = useQuery({
    queryKey: ['repository', project.id],
    queryFn: () => sourceApi.repository(project.id),
    refetchInterval: (q) => (q.state.data?.syncStatus === 'SYNCING' ? 2000 : false),
  });
  const ready = repo.data?.syncStatus === 'READY';
  const branches = useQuery({
    queryKey: ['source', project.id, 'branches'],
    queryFn: () => sourceApi.branches(project.id),
    enabled: ready,
  });
  const refs = (branches.data ?? []).filter((b) => b.sha).map((b) => b.name);
  return (
    <Stack spacing={2}>
      <Paper variant="outlined" sx={{ p: 3 }}>
        <Typography variant="h5" component="h2" gutterBottom>Development</Typography>
        {repo.error && <Alert severity="error">{errorMessage(repo.error)}</Alert>}
        {repo.data && <RepositoryPanel project={project} repo={repo.data} />}
      </Paper>
      {ready && (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Tabs value={tab} onChange={(_, v: number) => setTab(v)} sx={{ mb: 2 }} variant="scrollable">
            <Tab label="Files" />
            <Tab label="Branches" />
            <Tab label="History" />
            <Tab label="Changes" />
            <Tab label="Pull requests and log" />
          </Tabs>
          {tab === 0 && <FilesTab project={project} refs={refs} />}
          {tab === 1 && <BranchesTab project={project} onAuthorization={(op, target) => setAuthorization({ op, target })} />}
          {tab === 2 && <HistoryTab project={project} refs={refs} current={repo.data?.currentBranch ?? null} />}
          {tab === 3 && <ChangesTab project={project} />}
          {tab === 4 && <HistoryOfWorkTab project={project} />}
        </Paper>
      )}
      {authorization && (
        <AuthorizationDialog project={project} operation={authorization.op} target={authorization.target}
          onClose={() => setAuthorization(null)} />
      )}
    </Stack>
  );
}
