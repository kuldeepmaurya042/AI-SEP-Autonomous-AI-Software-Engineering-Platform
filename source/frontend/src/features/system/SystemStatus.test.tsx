import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { SystemStatus } from './SystemStatus';

function renderWithClient() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <SystemStatus />
    </QueryClientProvider>,
  );
}

describe('SystemStatus', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows product and version from the API', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ product: 'AI-SEP', version: '0.1.0' }), { status: 200 }),
      ),
    );
    renderWithClient();
    expect(await screen.findByRole('heading', { name: 'AI-SEP' })).toBeInTheDocument();
    expect(screen.getByText('Version 0.1.0')).toBeInTheDocument();
  });

  it('shows an error when the server is unreachable', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('oops', { status: 503 })));
    renderWithClient();
    expect(await screen.findByRole('alert')).toHaveTextContent('could not be reached');
  });
});
