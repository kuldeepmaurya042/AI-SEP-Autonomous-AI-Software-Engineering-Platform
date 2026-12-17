import { Alert, Button, Checkbox, FormControlLabel, FormGroup, FormLabel, Paper, Stack, TextField, Typography } from '@mui/material';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { projectsApi, STAGES, type Project, type Stage } from '../../api/projects';
import { errorMessage } from '../auth/AuthCard';
import { UnavailableNote } from './Unavailable';

const lines = (text: string) => text.split('\n').map((l) => l.trim()).filter(Boolean);

/** Target scope, build and test commands, fix-loop cycle limit (FR-PRJ-009). */
export function SettingsSection({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const editable = project.allowedOperations.includes('PROJECT_SETTINGS_UPDATE');
  const s = project.settings;
  const [scope, setScope] = useState<Stage[]>(s.targetScope);
  const [build, setBuild] = useState(s.buildCommands.join('\n'));
  const [test, setTest] = useState(s.testCommands.join('\n'));
  const [cycles, setCycles] = useState(String(s.cycleLimit));
  const save = useMutation({
    mutationFn: () => projectsApi.updateSettings(project.id, s.version, {
      targetScope: scope, buildCommands: lines(build), testCommands: lines(test), cycleLimit: Number(cycles),
    }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['project', project.id] }),
  });
  return (
    <Paper variant="outlined" sx={{ p: 2 }}>
      <Typography variant="h5" component="h2" gutterBottom>Settings</Typography>
      <Stack spacing={2} sx={{ maxWidth: 560 }}>
        {save.error ? <Alert severity="error">{errorMessage(save.error)}</Alert> : null}
        {save.isSuccess && <Alert severity="success">Saved.</Alert>}
        <FormGroup>
          <FormLabel>Target scope</FormLabel>
          {STAGES.map((st) => (
            <FormControlLabel key={st.key} label={st.label} disabled={!editable} control={
              <Checkbox checked={scope.includes(st.key)}
                onChange={(e) => setScope(e.target.checked ? [...scope, st.key] : scope.filter((x) => x !== st.key))} />
            } />
          ))}
        </FormGroup>
        <TextField label="Build commands (one per line)" multiline minRows={2} value={build} disabled={!editable}
          onChange={(e) => setBuild(e.target.value)} />
        <TextField label="Test commands (one per line)" multiline minRows={2} value={test} disabled={!editable}
          onChange={(e) => setTest(e.target.value)} />
        <TextField label="Fix-loop cycle limit" type="number" value={cycles} disabled={!editable}
          slotProps={{ htmlInput: { min: 1, max: 20 } }} onChange={(e) => setCycles(e.target.value)} />
        <UnavailableNote project={project} op="PROJECT_SETTINGS_UPDATE" action="Changing settings" />
        {editable && (
          <Button variant="contained" sx={{ alignSelf: 'flex-start' }} disabled={save.isPending} onClick={() => save.mutate()}>Save</Button>
        )}
      </Stack>
    </Paper>
  );
}
