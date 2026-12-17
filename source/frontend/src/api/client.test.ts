import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, api } from './client';

describe('api client', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT';
  });

  it('sends the CSRF token on state-changing requests only', async () => {
    document.cookie = 'XSRF-TOKEN=abc%20123';
    const fetchMock = vi.fn().mockImplementation(() => Promise.resolve(new Response('{}', { status: 200 })));
    vi.stubGlobal('fetch', fetchMock);

    await api('/api/v1/x', { method: 'POST', body: '{}' });
    await api('/api/v1/x');

    const postHeaders = fetchMock.mock.calls[0]![1].headers as Headers;
    const getHeaders = fetchMock.mock.calls[1]![1].headers as Headers;
    expect(postHeaders.get('X-XSRF-TOKEN')).toBe('abc 123');
    expect(getHeaders.get('X-XSRF-TOKEN')).toBeNull();
  });

  it('maps Problem Details to ApiError', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(() =>
        Promise.resolve(
          new Response(JSON.stringify({ status: 422, code: 'TEST_RULE', detail: 'Nope', correlationId: 'c1' }), {
            status: 422,
          }),
        ),
      ),
    );
    await expect(api('/api/v1/x')).rejects.toMatchObject({
      problem: { code: 'TEST_RULE', correlationId: 'c1' },
    });
    await expect(api('/api/v1/x')).rejects.toBeInstanceOf(ApiError);
  });
});
