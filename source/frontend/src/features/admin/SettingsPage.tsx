import {
  Alert, Box, Button, Checkbox, Chip, FormControlLabel, MenuItem, Paper, Stack, TextField, Typography,
} from '@mui/material';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { settingsApi, type SettingFieldView, type SettingsSectionView, type SettingValue } from '../../api/admin';
import { errorMessage } from '../auth/AuthCard';

/**
 * Runtime settings (FR-CFG-002): limits, upload sizes, password policy, SMTP, the malware scanner and
 * the organization. Changes apply without a restart, are versioned and audited; secrets are never shown.
 */
export function SettingsPage() {
  const sections = useQuery({ queryKey: ['admin-settings'], queryFn: settingsApi.list });
  return (
    <Stack spacing={2}>
      <Typography variant="h4" component="h1">Settings</Typography>
      <Typography color="text.secondary">
        Values marked “default” come from application.yml. Changes take effect at once and are recorded in the audit log.
      </Typography>
      {sections.isError ? <Alert severity="error">{errorMessage(sections.error)}</Alert> : null}
      {sections.data?.map((s) => <SectionForm key={s.key} section={s} />)}
    </Stack>
  );
}

function SectionForm({ section }: { section: SettingsSectionView }) {
  const queryClient = useQueryClient();
  const [draft, setDraft] = useState<Record<string, SettingValue>>({});
  const [saved, setSaved] = useState(false);
  const save = useMutation({
    mutationFn: (values: Record<string, SettingValue>) => settingsApi.update(section.key, section.version, values),
    onSuccess: (updated) => {
      queryClient.setQueryData<SettingsSectionView[]>(['admin-settings'], (old) => old?.map((s) => (s.key === updated.key ? updated : s)));
      setDraft({});
      setSaved(true);
    },
  });
  const change = (name: string, value: SettingValue) => { setSaved(false); setDraft((d) => ({ ...d, [name]: value })); };
  const dirty = Object.keys(draft).length > 0;
  const headingId = `settings-${section.key}`;
  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby={headingId}>
      <Typography variant="h6" component="h2" id={headingId}>{section.title}</Typography>
      <Typography variant="body2" color="text.secondary" gutterBottom>{section.description}</Typography>
      {save.error ? <Alert severity="error" sx={{ mb: 1 }}>{errorMessage(save.error)}</Alert> : null}
      {saved && !dirty ? <Alert severity="success" sx={{ mb: 1 }}>Saved (version {section.version}).</Alert> : null}
      <Stack spacing={2} sx={{ mt: 1 }}>
        {section.fields.map((f) => (
          <FieldInput key={f.name} section={section.key} field={f} value={f.name in draft ? draft[f.name] : undefined}
            onChange={(v) => change(f.name, v)} />
        ))}
      </Stack>
      <Box sx={{ mt: 2, display: 'flex', gap: 1 }}>
        <Button variant="contained" onClick={() => save.mutate(draft)} disabled={!dirty || save.isPending}>Save {section.title}</Button>
        <Button onClick={() => { setDraft({}); save.reset(); }} disabled={!dirty}>Discard changes</Button>
      </Box>
    </Paper>
  );
}

function FieldInput({ section, field, value, onChange }: {
  section: string; field: SettingFieldView; value: SettingValue | undefined; onChange: (v: SettingValue) => void;
}) {
  const id = `${section}-${field.name}`;
  const current = value === undefined ? field.value : value;
  const resetToDefault = field.overridden && field.type !== 'SECRET' && value === undefined;
  const status = field.type === 'SECRET'
    ? <Chip size="small" label={field.secretSet ? 'Stored' : 'Not set'} />
    : <Chip size="small" variant="outlined" label={value === null ? 'Default on save' : field.overridden ? 'Changed' : 'Default'} />;
  const resetButton = resetToDefault
    ? <Button size="small" onClick={() => onChange(null)}>Use default ({String(field.defaultValue)})</Button>
    : null;
  if (field.type === 'BOOLEAN') {
    return (
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
        <FormControlLabel control={<Checkbox id={id} checked={Boolean(current ?? field.defaultValue)} onChange={(e) => onChange(e.target.checked)} />}
          label={field.label} />
        {status}{resetButton}
        <Typography variant="caption" color="text.secondary">{field.help}</Typography>
      </Stack>
    );
  }
  if (field.type === 'SECRET') {
    return (
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'center' } }}>
        <TextField id={id} size="small" type="password" label={field.label} autoComplete="new-password"
          value={typeof value === 'string' ? value : ''} onChange={(e) => onChange(e.target.value)}
          helperText={field.secretSet ? `${field.help} Leave empty to keep the stored value.` : field.help} sx={{ minWidth: 320 }} />
        {status}
        {field.secretSet ? <Button size="small" onClick={() => onChange('')}>Remove stored value</Button> : null}
      </Stack>
    );
  }
  const shown = current === null ? field.defaultValue : current;
  const common = {
    id, size: 'small' as const, label: field.unit ? `${field.label} (${field.unit})` : field.label,
    helperText: field.type === 'INTEGER' && field.min !== null && field.max !== null ? `${field.help} Allowed: ${field.min}–${field.max}.` : field.help,
    sx: { minWidth: 320 },
  };
  return (
    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'center' } }}>
      {field.type === 'CHOICE' ? (
        <TextField {...common} select value={String(shown ?? '')} onChange={(e) => onChange(e.target.value)}>
          {field.options.map((o) => <MenuItem key={o} value={o}>{o}</MenuItem>)}
        </TextField>
      ) : (
        <TextField {...common} type={field.type === 'INTEGER' ? 'number' : field.type === 'EMAIL' ? 'email' : 'text'}
          value={shown ?? ''} slotProps={field.type === 'INTEGER' ? { htmlInput: { min: field.min ?? undefined, max: field.max ?? undefined } } : undefined}
          onChange={(e) => onChange(field.type === 'INTEGER' ? (e.target.value === '' ? '' : Number(e.target.value)) : e.target.value)} />
      )}
      {status}{resetButton}
    </Stack>
  );
}
