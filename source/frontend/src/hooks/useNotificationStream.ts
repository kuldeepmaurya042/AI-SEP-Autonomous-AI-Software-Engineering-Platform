import { useEffect } from 'react';
import type { Notification } from '../api/notifications';

/**
 * New notifications pushed on the user's own event stream (FR-DSH-004): the server sends them as
 * events named "notification". Job events on the same stream are ignored here.
 */
export function useNotificationStream(enabled: boolean, onNotification: (n: Partial<Notification>) => void) {
  useEffect(() => {
    if (!enabled || typeof EventSource === 'undefined') return undefined;
    const source = new EventSource('/api/v1/events/stream', { withCredentials: true });
    const listener = (message: MessageEvent) => {
      try {
        onNotification(JSON.parse(String(message.data)) as Partial<Notification>);
      } catch {
        // Not a notification this client understands.
      }
    };
    source.addEventListener('notification', listener as EventListener);
    return () => {
      source.removeEventListener('notification', listener as EventListener);
      source.close();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled]);
}
