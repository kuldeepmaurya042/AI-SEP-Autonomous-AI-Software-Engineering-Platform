import {
  Alert,
  Button,
  Chip,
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
import { generatedApi } from '../../api/generated';
import { errorMessage } from '../auth/AuthCard';

const FORMATS = ['DOCX', 'MARKDOWN', 'HTML', 'TEXT'];
const TYPES = ['BRD', 'SRS', 'SDD', 'ADR', 'DB_DESIGN', 'API_DOC', 'PROJECT_PLAN', 'RTM', 'TEST_PLAN', 'TEST_CASE_SPEC',
  'TEST_EXECUTION_REPORT', 'TEST_SUMMARY_REPORT', 'PERFORMANCE_TEST_REPORT', 'DEFECT_REPORT', 'SECURITY_ASSESSMENT',
  'RISK_ASSESSMENT', 'USER_MANUAL', 'ADMIN_MANUAL', 'INSTALL_GUIDE', 'BACKUP_RECOVERY', 'OPS_RUNBOOK', 'RELEASE_NOTES',
  'CHANGE_LOG', 'PROJECT_STATUS_REPORT'];

/**
 * Document templates (FR-DGN-004, -005): DOCX templates drive DOCX and PDF, Markdown/HTML/text
 * templates the other formats. An upload is checked by rendering a sample document and kept as an
 * inactive version; administrators preview it and activate it for every type or one type.
 */
export function DocumentTemplatesPage() {
  const queryClient = useQueryClient();
  const templates = useQuery({ queryKey: ['document-templates'], queryFn: generatedApi.templates });
  const [file, setFile] = useState<File | null>(null);
  const [format, setFormat] = useState('DOCX');
  const [documentType, setDocumentType] = useState('');
  const [note, setNote] = useState('');
  const [message, setMessage] = useState<{ severity: 'success' | 'error'; text: string } | null>(null);
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ['document-templates'] });
  const upload = useMutation({
    mutationFn: () => generatedApi.uploadTemplate(file as File, format, documentType, note),
    onSuccess: (t) => { setMessage({ severity: 'success', text: `Uploaded as version ${t.versionNo}; preview it, then activate it.` }); setFile(null); refresh(); },
    onError: (e) => setMessage({ severity: 'error', text: errorMessage(e) }),
  });
  const toggle = useMutation({
    mutationFn: (v: { id: string; activate: boolean }) => (v.activate ? generatedApi.activateTemplate(v.id) : generatedApi.deactivateTemplate(v.id)),
    onSuccess: refresh,
    onError: (e) => setMessage({ severity: 'error', text: errorMessage(e) }),
  });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Document templates</Typography>
      {message && <Alert severity={message.severity}>{message.text}</Alert>}
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h6" component="h2" gutterBottom>Upload a template</Typography>
        <Typography color="text.secondary" gutterBottom>
          A DOCX template needs a paragraph containing {'{{body}}'}; {'{{documentNumber}}'}, {'{{title}}'}, {'{{version}}'},
          {' '}{'{{status}}'}, {'{{date}}'}, {'{{ownerRole}}'}, {'{{projectName}}'}, {'{{projectKey}}'}, {'{{baseline}}'} and
          {' '}{'{{commit}}'} are replaced anywhere, including headers and footers.
        </Typography>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
          <Button variant="outlined" component="label">
            {file ? file.name : 'Choose file'}
            <input type="file" hidden aria-label="Template file" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
          </Button>
          <TextField select size="small" label="Format" value={format} onChange={(e) => setFormat(e.target.value)}>
            {FORMATS.map((f) => <MenuItem key={f} value={f}>{f}</MenuItem>)}
          </TextField>
          <TextField select size="small" label="Document type" value={documentType} sx={{ minWidth: 220 }}
            onChange={(e) => setDocumentType(e.target.value)}>
            <MenuItem value="">Every type (default)</MenuItem>
            {TYPES.map((t) => <MenuItem key={t} value={t}>{t}</MenuItem>)}
          </TextField>
          <TextField size="small" label="Note" value={note} onChange={(e) => setNote(e.target.value)} />
          <Button variant="contained" disabled={!file || upload.isPending} onClick={() => upload.mutate()}>Upload</Button>
        </Stack>
      </Paper>
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Table size="small" aria-label="Templates">
          <TableHead>
            <TableRow>
              <TableCell>Type</TableCell><TableCell>Format</TableCell><TableCell>Version</TableCell><TableCell>Status</TableCell>
              <TableCell>Note</TableCell><TableCell /><TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {(templates.data ?? []).map((t) => (
              <TableRow key={t.id}>
                <TableCell>{t.documentType ?? 'Every type'}</TableCell>
                <TableCell>{t.format}</TableCell>
                <TableCell>v{t.versionNo}</TableCell>
                <TableCell><Chip size="small" color={t.status === 'ACTIVE' ? 'success' : 'default'} label={t.status === 'ACTIVE' ? 'Active' : 'Inactive'} /></TableCell>
                <TableCell>{t.note}</TableCell>
                <TableCell>
                  <Link href={generatedApi.templateUrl(t.id, 'preview')}>Preview</Link>{' · '}
                  <Link href={generatedApi.templateUrl(t.id, 'download')}>Download</Link>
                </TableCell>
                <TableCell align="right">
                  {t.status === 'INACTIVE' && <Button size="small" onClick={() => toggle.mutate({ id: t.id, activate: true })}>Activate</Button>}
                  {t.status === 'ACTIVE' && t.documentType && (
                    <Button size="small" onClick={() => toggle.mutate({ id: t.id, activate: false })}>Deactivate</Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Paper>
    </Stack>
  );
}
