import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  FormControlLabel,
  MenuItem,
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
import { useState } from 'react';
import type { Project } from '../../api/projects';
import { REGISTERS, requirementsApi, type Question } from '../../api/requirements';
import { errorMessage } from '../auth/AuthCard';
import { AnalysisButton } from './RequirementsSection';

const humanize = (s: string) => s.charAt(0) + s.slice(1).toLowerCase().replaceAll('_', ' ');

function QuestionCard({ project, question }: { project: Project; question: Question }) {
  const queryClient = useQueryClient();
  const canAnswer = project.allowedOperations.includes('CLARIFICATION_ANSWER') && !question.duplicateOfKey;
  const [text, setText] = useState(question.answer?.answerText ?? '');
  const [selected, setSelected] = useState<string[]>(question.answer?.selectedOptions ?? []);
  const [assumption, setAssumption] = useState(question.answer?.asAssumption ?? false);
  const save = useMutation({
    mutationFn: (finalAnswer: boolean) =>
      requirementsApi.answer(question.id, { answerText: text, selectedOptions: selected, asAssumption: assumption, finalAnswer }),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['questionnaire', project.id] });
      await queryClient.invalidateQueries({ queryKey: ['registers', project.id] });
    },
  });
  const toggle = (o: string) => setSelected(selected.includes(o) ? selected.filter((s) => s !== o) : [...selected, o]);
  const answered = question.answer?.finalAnswer;
  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="section" aria-label={question.key}>
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap', mb: 1 }}>
        <Typography variant="subtitle1" component="h3" sx={{ fontWeight: 600 }}>{question.key}</Typography>
        <Chip size="small" label={question.priority === 'MANDATORY' ? 'Mandatory' : 'Optional'}
          color={question.priority === 'MANDATORY' ? 'warning' : 'default'} />
        <Chip size="small" variant="outlined" label={humanize(question.category)} />
        {question.lens && <Chip size="small" variant="outlined" label={humanize(question.lens)} />}
        {answered && <Chip size="small" color="success" label={question.answer?.asAssumption ? 'Assumption recorded' : 'Answered'} />}
        {question.answer && !answered && <Chip size="small" color="info" label="Draft saved" />}
        {question.parentKey && <Typography variant="caption">Follow-up to {question.parentKey}</Typography>}
        {question.relatedRequirementKeys.length > 0 && (
          <Typography variant="caption">About {question.relatedRequirementKeys.join(', ')}</Typography>
        )}
      </Stack>
      <Typography sx={{ mb: 1 }}>{question.text}</Typography>
      <Typography variant="body2" color="text.secondary">Why we ask: {question.reason}</Typography>
      <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>If left open: {question.impact}</Typography>
      {question.duplicateOfKey ? (
        <Alert severity="info">This repeats {question.duplicateOfKey}; answer that question instead.</Alert>
      ) : canAnswer ? (
        <Stack spacing={1}>
          {question.suggestedAnswers.length > 0 && (
            <Box>
              {question.suggestedAnswers.map((o) => (
                <FormControlLabel key={o} control={<Checkbox checked={selected.includes(o)} onChange={() => toggle(o)} />} label={o} />
              ))}
            </Box>
          )}
          <TextField label="Your answer" value={text} onChange={(e) => setText(e.target.value)} multiline minRows={2} />
          {question.priority === 'OPTIONAL' && (
            <FormControlLabel control={<Checkbox checked={assumption} onChange={(e) => setAssumption(e.target.checked)} />}
              label="I don't know yet; record this as an assumption" />
          )}
          <Stack direction="row" spacing={1}>
            <Button variant="contained" size="small" onClick={() => save.mutate(true)}
              disabled={save.isPending || (!text.trim() && selected.length === 0)}>
              Submit answer
            </Button>
            <Button size="small" onClick={() => save.mutate(false)} disabled={save.isPending}>Save draft</Button>
          </Stack>
          {save.error && <Alert severity="error">{errorMessage(save.error)}</Alert>}
        </Stack>
      ) : question.answer ? (
        <Typography><strong>Answer:</strong> {[...question.answer.selectedOptions, question.answer.answerText].filter(Boolean).join(' — ')}</Typography>
      ) : (
        <Typography color="text.secondary">Not answered yet.</Typography>
      )}
    </Paper>
  );
}

function QuestionnaireTab({ project }: { project: Project }) {
  const questions = useQuery({ queryKey: ['questionnaire', project.id], queryFn: () => requirementsApi.questionnaire(project.id) });
  const [filter, setFilter] = useState<'open' | 'all'>('open');
  const list = questions.data ?? [];
  const open = list.filter((q) => !q.answer?.finalAnswer && !q.duplicateOfKey);
  const mandatoryOpen = open.filter((q) => q.priority === 'MANDATORY').length;
  const shown = filter === 'open' ? open : list;
  const rounds = [...new Set(shown.map((q) => q.round))];
  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={2} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
        <AnalysisButton project={project} mode="FOLLOW_UP" label="Ask follow-up questions" />
        <TextField select size="small" label="Show" value={filter} onChange={(e) => setFilter(e.target.value as 'open' | 'all')}>
          <MenuItem value="open">Open questions</MenuItem>
          <MenuItem value="all">All questions</MenuItem>
        </TextField>
        {list.length > 0 && (
          <Typography color={mandatoryOpen ? 'warning.main' : 'success.main'}>
            {mandatoryOpen ? `${mandatoryOpen} mandatory question(s) open` : 'All mandatory questions are answered'}
          </Typography>
        )}
      </Stack>
      {questions.error && <Alert severity="error">{errorMessage(questions.error)}</Alert>}
      {list.length === 0 && !questions.isPending && (
        <Typography color="text.secondary">No questions yet. Run the requirements analysis to get the clarification questionnaire.</Typography>
      )}
      {rounds.map((round) => (
        <Stack key={round} spacing={1}>
          <Typography variant="h6" component="h3">{round}</Typography>
          {shown.filter((q) => q.round === round).map((q) => <QuestionCard key={q.id} project={project} question={q} />)}
        </Stack>
      ))}
      {filter === 'open' && list.length > 0 && open.length === 0 && <Typography>Every question is answered.</Typography>}
    </Stack>
  );
}

function RegistersTab({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const canEdit = project.allowedOperations.includes('REQUIREMENT_EDIT');
  const entries = useQuery({ queryKey: ['registers', project.id], queryFn: () => requirementsApi.registers(project.id) });
  const [register, setRegister] = useState('RISK');
  const [text, setText] = useState('');
  const add = useMutation({
    mutationFn: () => requirementsApi.addRegister(project.id, register, text),
    onSuccess: async () => {
      setText('');
      await queryClient.invalidateQueries({ queryKey: ['registers', project.id] });
    },
  });
  return (
    <Stack spacing={2}>
      {canEdit && (
        <Stack direction="row" spacing={2}>
          <TextField select size="small" label="Register" value={register} onChange={(e) => setRegister(e.target.value)} sx={{ minWidth: 160 }}>
            {Object.entries(REGISTERS).map(([k, v]) => <MenuItem key={k} value={k}>{v}</MenuItem>)}
          </TextField>
          <TextField size="small" label="Entry" value={text} onChange={(e) => setText(e.target.value)} fullWidth />
          <Button variant="outlined" onClick={() => add.mutate()} disabled={add.isPending || !text.trim()}>Add</Button>
        </Stack>
      )}
      {add.error && <Alert severity="error">{errorMessage(add.error)}</Alert>}
      {entries.error && <Alert severity="error">{errorMessage(entries.error)}</Alert>}
      {Object.entries(REGISTERS).map(([k, label]) => {
        const rows = (entries.data ?? []).filter((e) => e.register === k);
        return (
          <Box key={k}>
            <Typography variant="h6" component="h3">{label}</Typography>
            {rows.length === 0 ? (
              <Typography color="text.secondary" variant="body2">None recorded.</Typography>
            ) : (
              <Table size="small" aria-label={label}>
                <TableHead><TableRow><TableCell>Key</TableCell><TableCell>Entry</TableCell><TableCell>Source</TableCell></TableRow></TableHead>
                <TableBody>
                  {rows.map((e) => (
                    <TableRow key={e.id}><TableCell>{e.entryKey}</TableCell><TableCell>{e.text}</TableCell><TableCell>{humanize(e.source)}</TableCell></TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </Box>
        );
      })}
    </Stack>
  );
}

/** Clarifications: the consolidated questionnaire by round, answers and the registers (FR-REQ-021..026). */
export function ClarificationsSection({ project }: { project: Project }) {
  const [tab, setTab] = useState(0);
  return (
    <Paper variant="outlined" sx={{ p: 3 }}>
      <Typography variant="h5" component="h2" gutterBottom>Clarifications</Typography>
      <Tabs value={tab} onChange={(_, v: number) => setTab(v)} sx={{ mb: 2 }}>
        <Tab label="Questionnaire" />
        <Tab label="Assumptions, constraints, risks and open issues" />
      </Tabs>
      {tab === 0 ? <QuestionnaireTab project={project} /> : <RegistersTab project={project} />}
    </Paper>
  );
}
