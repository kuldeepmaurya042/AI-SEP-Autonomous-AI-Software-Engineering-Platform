import { Box, Button, type ButtonProps, Typography } from '@mui/material';
import { useId } from 'react';
import type { Project } from '../../api/projects';

/**
 * Why an action is unavailable (NFR-USE-02): the missing capability, project role, cloud AI opt-in,
 * budget or project state, as reported by the server for this user.
 */
export function unavailableReason(project: Project, op: string): string | undefined {
  return project.allowedOperations.includes(op) ? undefined : project.unavailableOperations?.[op];
}

/** A short note in place of an action the user cannot take, with the reason. */
export function UnavailableNote({ project, op, action }: { project: Project; op: string; action: string }) {
  const reason = unavailableReason(project, op);
  if (!reason) return null;
  return <Typography variant="body2" color="text.secondary">{action} is not available: {reason}</Typography>;
}

/**
 * The action's button: enabled when the operation is allowed, otherwise shown disabled with the reason
 * next to it (linked with aria-describedby, so screen readers announce it too).
 */
export function GatedButton({ project, op, children, disabled, ...props }: ButtonProps & { project: Project; op: string }) {
  const id = useId();
  const reason = unavailableReason(project, op);
  if (project.allowedOperations.includes(op)) {
    return <Button {...props} disabled={disabled}>{children}</Button>;
  }
  if (!reason) return null;
  return (
    <Box sx={{ display: 'inline-flex', flexDirection: 'column', alignItems: 'flex-start' }}>
      <Button {...props} disabled aria-describedby={id}>{children}</Button>
      <Typography id={id} variant="caption" color="text.secondary" sx={{ maxWidth: 320 }}>{reason}</Typography>
    </Box>
  );
}
