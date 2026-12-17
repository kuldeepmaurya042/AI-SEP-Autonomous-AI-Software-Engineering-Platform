import { useEffect, useState } from 'react';
import type { LiveEvent } from '../api/agents';

/**
 * Live job events of a project over Server-Sent Events (FR-DSH-003). The browser reconnects by
 * itself and sends Last-Event-ID, so nothing is missed across short disconnects.
 */
export function useProjectEvents(projectId: string, onEvent: (event: LiveEvent) => void): boolean {
  const [connected, setConnected] = useState(false);
  useEffect(() => {
    if (typeof EventSource === 'undefined') return undefined;
    const source = new EventSource(`/api/v1/projects/${projectId}/events/stream`, { withCredentials: true });
    source.onopen = () => setConnected(true);
    source.onerror = () => setConnected(false);
    source.onmessage = (message) => {
      try {
        onEvent(JSON.parse(message.data) as LiveEvent);
      } catch {
        // Not an event this client understands.
      }
    };
    return () => source.close();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [projectId]);
  return connected;
}
