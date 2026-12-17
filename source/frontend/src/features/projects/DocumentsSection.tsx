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
  Paper,
  Stack,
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
import { useRef, useState } from 'react';
import Markdown from 'react-markdown';
import { documentsApi, type DocumentVersion, type Fragment, type ProjectDocument } from '../../api/documents';
import type { Project } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const ACCEPT = '.pdf,.docx,.doc,.xlsx,.xls,.csv,.txt,.md,.pptx,.ppt,.rtf,.odt,.ods,.png,.jpg,.jpeg,.tif,.tiff';

const PARSE_LABELS: Record<string, { label: string; color: 'default' | 'success' | 'warning' | 'error' | 'info' }> = {
  PENDING: { label: 'Waiting to parse', color: 'info' },
  RUNNING: { label: 'Parsing…', color: 'info' },
  OK: { label: 'Parsed', color: 'success' },
  PARTIAL: { label: 'Partly parsed', color: 'warning' },
  EMPTY: { label: 'No text found', color: 'warning' },
  ENCRYPTED: { label: 'Password-protected', color: 'error' },
  CORRUPT: { label: 'Damaged file', color: 'error' },
  FAILED: { label: 'Parsing failed', color: 'error' },
  NOT_PARSED: { label: 'Not parsed', color: 'default' },
};

const SCAN_LABELS: Record<string, string> = {
  CLEAN: 'Scanned, clean',
  UNSCANNED: 'Not scanned',
  NOT_APPLICABLE: 'Typed text',
  INFECTED: 'Infected',
};

export function formatBytes(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

function refLabel(ref: Record<string, unknown>): string {
  return Object.entries(ref)
    .map(([k, v]) => `${k} ${String(v)}`)
    .join(', ');
}

function ParseChip({ version }: { version: DocumentVersion }) {
  const p = PARSE_LABELS[version.parseStatus] ?? { label: version.parseStatus, color: 'default' as const };
  return <Chip size="small" label={p.label} color={p.color} title={version.parseDetail ?? undefined} />;
}

/** Requirement documents: upload, typed Markdown, versions, scan and parse status, extracted text (FR-DOC-001..013). */
export function DocumentsSection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const canUpload = project.allowedOperations.includes('DOCUMENT_UPLOAD');
  const documents = useQuery({
    queryKey: ['documents', project.id],
    queryFn: () => documentsApi.list(project.id),
    refetchInterval: (q) =>
      q.state.data?.some((d) => d.current && ['PENDING', 'RUNNING'].includes(d.current.parseStatus)) ? 2000 : false,
  });
  const fileInput = useRef<HTMLInputElement>(null);
  const [versionOf, setVersionOf] = useState<string | undefined>();
  const [editor, setEditor] = useState(false);
  const [open, setOpen] = useState<ProjectDocument | null>(null);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['documents', project.id] });
  // ERR-12: several files can be chosen at once; each is uploaded on its own, so one refused file
  // does not stop the others, and each failure is reported with its reason.
  const upload = useMutation({
    mutationFn: async (files: File[]) => {
      if (versionOf && files.length > 1) {
        return [{ name: files[0]?.name ?? '', message: 'A new version takes one file.' }];
      }
      const failures: { name: string; message: string }[] = [];
      for (const file of files) {
        try {
          await documentsApi.upload(project.id, file, versionOf);
        } catch (e) {
          failures.push({ name: file.name, message: errorMessage(e) });
        }
      }
      return failures;
    },
    onSuccess: refresh,
    onSettled: () => setVersionOf(undefined),
  });
  const failures = upload.data ?? [];

  const pick = (documentId?: string) => {
    setVersionOf(documentId);
    fileInput.current?.click();
  };

  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
        <Typography variant="h6" component="h3" sx={{ flexGrow: 1 }}>Documents</Typography>
        <UnavailableNote project={project} op="DOCUMENT_UPLOAD" action="Adding documents" />
        {canUpload && (
          <>
            <Button variant="outlined" onClick={() => setEditor(true)}>Write requirements</Button>
            <Button variant="contained" disabled={upload.isPending} onClick={() => pick()}>
              {upload.isPending ? 'Uploading…' : 'Upload document'}
            </Button>
          </>
        )}
        <input
          ref={fileInput}
          type="file"
          hidden
          multiple
          accept={ACCEPT}
          aria-label="Document file"
          onChange={(e) => {
            const files = Array.from(e.target.files ?? []);
            e.target.value = '';
            if (files.length > 0) upload.mutate(files);
          }}
        />
      </Box>
      <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
        Files are checked for type and malware, stored unchanged with a SHA-256 hash, and parsed in an isolated sandbox.
        Uploading a file with the same name adds a new version. You can choose several files at once; each is checked
        and parsed on its own.
      </Typography>
      {upload.isError && <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(upload.error)}</Alert>}
      {failures.length > 0 && (
        <Alert severity="error" sx={{ mb: 1 }}>
          {failures.length === 1 ? 'One file was not added:' : `${failures.length} files were not added:`}
          <Box component="ul" sx={{ m: 0, pl: 2 }} aria-label="Files not added">
            {failures.map((f) => <li key={f.name}><strong>{f.name}</strong>: {f.message}</li>)}
          </Box>
        </Alert>
      )}
      {documents.isError && <Alert severity="error">{errorMessage(documents.error)}</Alert>}
      {documents.data?.length === 0 && <Typography>No documents yet.</Typography>}
      {documents.data && documents.data.length > 0 && (
        <Table size="small" aria-label="Documents">
          <TableHead>
            <TableRow>
              <TableCell>Name</TableCell>
              <TableCell>Version</TableCell>
              <TableCell>Size</TableCell>
              <TableCell>Scan</TableCell>
              <TableCell>Parsing</TableCell>
              <TableCell>Updated</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {documents.data.map((d) => (
              <TableRow key={d.id}>
                <TableCell>
                  <Link component="button" onClick={() => setOpen(d)}>{d.logicalName}</Link>
                </TableCell>
                <TableCell>v{d.currentVersion}</TableCell>
                <TableCell>{d.current ? formatBytes(d.current.sizeBytes) : ''}</TableCell>
                <TableCell>{d.current ? SCAN_LABELS[d.current.scanStatus] ?? d.current.scanStatus : ''}</TableCell>
                <TableCell>{d.current && <ParseChip version={d.current} />}</TableCell>
                <TableCell>{new Date(d.updatedAt).toLocaleString()}</TableCell>
                <TableCell>
                  {canUpload && (
                    <Button size="small" onClick={() => pick(d.id)} aria-label={`New version of ${d.logicalName}`}>
                      New version
                    </Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {editor && <MarkdownEditor project={project} onClose={() => setEditor(false)} onSaved={refresh} />}
      {open && <DocumentDialog document={open} onClose={() => setOpen(null)} />}
    </Paper>
  );
}

function MarkdownEditor({ project, onClose, onSaved }: { project: Project; onClose: () => void; onSaved: () => void }) {
  const [title, setTitle] = useState('');
  const [markdown, setMarkdown] = useState('');
  const [tab, setTab] = useState(0);
  const save = useMutation({
    mutationFn: () => documentsApi.submitText(project.id, title.trim(), markdown),
    onSuccess: () => {
      onSaved();
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md">
      <DialogTitle>Write requirements</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          {save.isError && <Alert severity="error">{errorMessage(save.error)}</Alert>}
          <TextField label="Title" value={title} onChange={(e) => setTitle(e.target.value)} required slotProps={{ htmlInput: { maxLength: 200 } }} />
          <Tabs value={tab} onChange={(_, v: number) => setTab(v)} aria-label="Editor mode">
            <Tab label="Write" />
            <Tab label="Preview" />
          </Tabs>
          {tab === 0 ? (
            <TextField label="Markdown" value={markdown} onChange={(e) => setMarkdown(e.target.value)} multiline minRows={12} />
          ) : (
            <Box sx={{ border: 1, borderColor: 'divider', borderRadius: 1, p: 2, minHeight: 200 }} data-testid="markdown-preview">
              <Markdown skipHtml>{markdown}</Markdown>
            </Box>
          )}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="contained" disabled={!title.trim() || !markdown.trim() || save.isPending} onClick={() => save.mutate()}>
          Save
        </Button>
      </DialogActions>
    </Dialog>
  );
}

function DocumentDialog({ document, onClose }: { document: ProjectDocument; onClose: () => void }) {
  const versions = useQuery({ queryKey: ['document-versions', document.id], queryFn: () => documentsApi.versions(document.id) });
  const [selected, setSelected] = useState(document.currentVersion);
  const fragments = useQuery({
    queryKey: ['fragments', document.id, selected],
    queryFn: () => documentsApi.fragments(document.id, selected),
  });
  const version = versions.data?.find((v) => v.versionNo === selected);
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>{document.logicalName}</DialogTitle>
      <DialogContent>
        {versions.isError && <Alert severity="error">{errorMessage(versions.error)}</Alert>}
        {versions.data && (
          <Table size="small" aria-label="Versions" sx={{ mb: 2 }}>
            <TableHead>
              <TableRow>
                <TableCell>Version</TableCell>
                <TableCell>File</TableCell>
                <TableCell>Type</TableCell>
                <TableCell>SHA-256</TableCell>
                <TableCell>Parsing</TableCell>
                <TableCell>Uploaded</TableCell>
                <TableCell />
              </TableRow>
            </TableHead>
            <TableBody>
              {versions.data.map((v) => (
                <TableRow key={v.id} selected={v.versionNo === selected} hover onClick={() => setSelected(v.versionNo)} sx={{ cursor: 'pointer' }}>
                  <TableCell>v{v.versionNo}</TableCell>
                  <TableCell>{v.originalFilename} ({formatBytes(v.sizeBytes)})</TableCell>
                  <TableCell>{v.detectedType}</TableCell>
                  <TableCell><code title={v.sha256}>{v.sha256.slice(0, 12)}…</code></TableCell>
                  <TableCell><ParseChip version={v} /></TableCell>
                  <TableCell>{new Date(v.createdAt).toLocaleString()}</TableCell>
                  <TableCell>
                    <Link href={documentsApi.originalUrl(document.id, v.versionNo)} onClick={(e) => e.stopPropagation()}>
                      Download
                    </Link>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        {version?.parseDetail && (
          <Alert severity={['OK', 'PARTIAL'].includes(version.parseStatus) ? 'info' : 'warning'} sx={{ mb: 1 }}>
            {version.parseDetail}
          </Alert>
        )}
        <Typography variant="subtitle1" component="h4">Extracted content of v{selected}</Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
          Extracted text is treated as data from the document, never as instructions.
        </Typography>
        {fragments.isError && <Alert severity="error">{errorMessage(fragments.error)}</Alert>}
        {fragments.data?.length === 0 && <Typography>No extracted content.</Typography>}
        <Stack spacing={1}>
          {fragments.data?.map((f) => <FragmentCard key={f.seq} fragment={f} />)}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Close</Button>
      </DialogActions>
    </Dialog>
  );
}

function FragmentCard({ fragment }: { fragment: Fragment }) {
  return (
    <Paper variant="outlined" sx={{ p: 1 }}>
      <Stack direction="row" spacing={1} sx={{ mb: 0.5 }}>
        <Chip size="small" label={fragment.kind} />
        <Typography variant="caption">{refLabel(fragment.ref)}</Typography>
        {fragment.confidence !== null && (
          <Chip
            size="small"
            color={fragment.lowConfidence ? 'warning' : 'default'}
            label={`OCR confidence ${fragment.confidence.toFixed(0)}%${fragment.lowConfidence ? ' (low)' : ''}`}
          />
        )}
        {fragment.partial && <Chip size="small" color="warning" label="Partial" />}
      </Stack>
      <Box component="pre" sx={{ whiteSpace: 'pre-wrap', m: 0, fontFamily: 'inherit' }}>{fragment.content}</Box>
    </Paper>
  );
}
