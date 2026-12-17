/** Problem Details returned by the API (RFC 9457, SDD 13.1). */
export interface Problem {
  status: number;
  code: string;
  detail?: string;
  correlationId?: string;
}

export class ApiError extends Error {
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.code);
    this.problem = problem;
  }
}

function readCookie(name: string): string | undefined {
  return document.cookie
    .split('; ')
    .find((part) => part.startsWith(`${name}=`))
    ?.split('=')[1];
}

/**
 * The single fetch wrapper: same-origin cookies, CSRF header on state-changing requests,
 * Problem Details mapped to ApiError.
 */
export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  return (await apiWithHeaders<T>(path, init)).data;
}

/** Like {@link api}, also returning the response headers (for ETag-based optimistic locking). */
export async function apiWithHeaders<T>(path: string, init: RequestInit = {}): Promise<{ data: T; headers: Headers }> {
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  const method = (init.method ?? 'GET').toUpperCase();
  if (method !== 'GET' && method !== 'HEAD') {
    const csrf = readCookie('XSRF-TOKEN');
    if (csrf) headers.set('X-XSRF-TOKEN', decodeURIComponent(csrf));
    if (typeof init.body === 'string' && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
  }
  const response = await fetch(path, { ...init, headers, credentials: 'same-origin' });
  if (!response.ok) {
    let problem: Problem = { status: response.status, code: `HTTP_${response.status}` };
    try {
      problem = { ...problem, ...((await response.json()) as Partial<Problem>) };
    } catch {
      // Body was not JSON; keep the generic problem.
    }
    throw new ApiError(problem);
  }
  if (response.status === 204) return { data: undefined as T, headers: response.headers };
  return { data: (await response.json()) as T, headers: response.headers };
}
