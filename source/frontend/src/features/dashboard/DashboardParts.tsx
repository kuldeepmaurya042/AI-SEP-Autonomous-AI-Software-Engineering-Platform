import { Box, Chip, Link, Paper, Stack, Typography } from '@mui/material';
import { Link as RouterLink } from 'react-router';
import { type Indicator, type Panel, STATUS_COLOR, STATUS_LABEL } from '../../api/dashboard';

/** One administrator indicator (FR-DSH-001). */
export function IndicatorCard({ indicator }: { indicator: Indicator }) {
  const id = `indicator-${indicator.key}`;
  return (
    <Paper variant="outlined" component="section" aria-labelledby={id} sx={{ p: 2, height: '100%' }}>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'flex-start', mb: 1 }}>
        <Typography variant="subtitle1" component="h2" id={id}>{indicator.title}</Typography>
        <Chip size="small" color={STATUS_COLOR[indicator.status]} label={STATUS_LABEL[indicator.status]} />
      </Stack>
      <Typography variant="h5" component="p" sx={{ mb: 1 }}>{indicator.headline}</Typography>
      <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: '1fr auto', columnGap: 2, rowGap: 0.5 }}>
        {indicator.metrics.map((m) => (
          <Box key={m.label} sx={{ display: 'contents' }}>
            <Typography component="dt" variant="body2" color="text.secondary">{m.label}</Typography>
            <Typography component="dd" variant="body2" sx={{ m: 0, textAlign: 'right' }}>{m.value}</Typography>
          </Box>
        ))}
      </Box>
      {indicator.link && (
        <Link component={RouterLink} to={indicator.link} aria-label={`Open ${indicator.title}`} sx={{ display: 'inline-block', mt: 1 }}>
          Open
        </Link>
      )}
    </Paper>
  );
}

/** One user dashboard panel (FR-DSH-002). */
export function PanelCard({ panel }: { panel: Panel }) {
  const id = `panel-${panel.key}`;
  return (
    <Paper variant="outlined" component="section" aria-labelledby={id} sx={{ p: 2, height: '100%' }}>
      <Typography variant="subtitle1" component="h2" id={id} gutterBottom>
        {panel.title}{panel.total > panel.rows.length ? ` (${panel.rows.length} of ${panel.total})` : ''}
      </Typography>
      {panel.rows.length === 0 && <Typography variant="body2" color="text.secondary">{panel.empty}</Typography>}
      {panel.rows.length > 0 && (
        <Box component="ul" sx={{ listStyle: 'none', p: 0, m: 0 }}>
          {panel.rows.map((r, i) => (
            <Box component="li" key={`${r.label}-${i}`} sx={{ py: 0.75, borderTop: i ? 1 : 0, borderColor: 'divider' }}>
              <Stack direction="row" spacing={1} sx={{ alignItems: 'center', justifyContent: 'space-between' }}>
                {r.link ? <Link component={RouterLink} to={r.link}>{r.label}</Link> : <Typography variant="body2">{r.label}</Typography>}
                {(r.status === 'WARNING' || r.status === 'ALERT') && (
                  <Chip size="small" color={STATUS_COLOR[r.status]} label={STATUS_LABEL[r.status]} />
                )}
              </Stack>
              <Typography variant="body2" color="text.secondary">{r.detail}</Typography>
            </Box>
          ))}
        </Box>
      )}
    </Paper>
  );
}
