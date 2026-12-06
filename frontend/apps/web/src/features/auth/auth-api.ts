import {
  AuthContractViolation,
  decodeAuthJson,
  parseAccountDeletionAccepted,
  parseAccountDeletionProviderActionRequired,
  parseAuthBootstrap,
  parseAuthProblem,
  parseAuthenticatedAccount,
  parseLoginAttemptCreated,
  parseSignupContinuationState,
  type AccountDeletionAccepted,
  type AccountDeletionProviderActionRequired,
  type AuthBootstrap,
  type AuthPolicyAcceptance,
  type AuthProblem,
  type AuthReturnTarget,
  type AuthenticatedAccount,
  type LoginAttemptCreated,
  type SignupContinuationState,
} from '@pinpop/shared';

const AUTH_PREFIX = '/api/v1/auth/';
const CSRF_COOKIE = '__Host-pinpop_csrf';
const JSON_MEDIA_TYPE = 'application/json';
const PROBLEM_MEDIA_TYPE = 'application/problem+json';
const CANONICAL_32_BYTE_BASE64URL = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const SUCCESS_MAX_BYTES = 32 * 1_024;
const PROBLEM_MAX_BYTES = 8 * 1_024;
export const AUTH_API_REQUEST_DEADLINE_MS = 8_000;

export type AuthApiFailureKind = 'problem' | 'contract' | 'transport';
export type AuthTransportOutcome = 'outcome-unknown' | 'observed-response';

export class AuthApiFailure extends Error {
  constructor(
    readonly kind: AuthApiFailureKind,
    readonly problem: AuthProblem | null = null,
    readonly retryAfterSeconds: number | null = null,
    readonly transportOutcome: AuthTransportOutcome | null = kind === 'transport'
      ? 'outcome-unknown'
      : null,
  ) {
    super('Authentication request failed');
    this.name = 'AuthApiFailure';
  }
}

export class AuthCsrfCookieFailure extends AuthApiFailure {
  constructor() {
    super('contract');
    this.name = 'AuthCsrfCookieFailure';
  }
}

export class AuthApiTimeoutFailure extends AuthApiFailure {
  constructor(
    transportOutcome: AuthTransportOutcome = 'outcome-unknown',
    retryAfterSeconds: number | null = null,
  ) {
    super('transport', null, retryAfterSeconds, transportOutcome);
    this.name = 'AuthApiTimeoutFailure';
  }
}

export function isOutcomeUnknownTransportFailure(
  failure: unknown,
): failure is AuthApiFailure {
  return (
    failure instanceof AuthApiFailure &&
    failure.kind === 'transport' &&
    failure.transportOutcome === 'outcome-unknown'
  );
}

class AuthResponseTooLarge extends Error {}
class AuthRetryAfterViolation extends Error {}

export interface AuthApiDependencies {
  readonly fetch: typeof fetch;
  readonly cookieHeader: () => string;
  readonly origin: () => string;
}

function requireMediaType(value: string | null, expected: string): void {
  if (value === null) throw new AuthApiFailure('contract');
  const parts = value.split(';').map((part) => part.trim());
  if (parts[0]?.toLowerCase() !== expected) throw new AuthApiFailure('contract');
  if (parts.length === 1) return;
  if (parts.length !== 2 || !/^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? '')) {
    throw new AuthApiFailure('contract');
  }
}

function canonicalPath(path: string, browserOrigin: string): void {
  if (!path.startsWith(AUTH_PREFIX)) throw new AuthApiFailure('contract');
  let resolved: URL;
  try {
    resolved = new URL(path, browserOrigin);
  } catch {
    throw new AuthApiFailure('contract');
  }
  if (resolved.origin !== browserOrigin || `${resolved.pathname}${resolved.search}` !== path) {
    throw new AuthApiFailure('contract');
  }
}

export function readCsrfCookie(cookieHeader: string): string {
  const selected = cookieHeader
    .split(';')
    .map((part) => part.trim())
    .filter((part) => part.startsWith(`${CSRF_COOKIE}=`));
  if (selected.length !== 1) throw new AuthCsrfCookieFailure();
  const value = selected[0]?.slice(CSRF_COOKIE.length + 1) ?? '';
  if (!CANONICAL_32_BYTE_BASE64URL.test(value)) {
    throw new AuthCsrfCookieFailure();
  }
  return value;
}

function jsonHeaders(csrf: string): HeadersInit {
  return {
    Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
    'Content-Type': JSON_MEDIA_TYPE,
    'X-PinPop-CSRF': csrf,
  };
}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  while (true) {
    let result: ReadableStreamReadResult<Uint8Array>;
    try {
      result = await reader.read();
    } catch {
      throw new AuthApiFailure('transport');
    }
    if (result.done) break;
    length += result.value.byteLength;
    if (length > maximum) {
      try {
        await reader.cancel();
      } catch {
        // The response is already rejected for exceeding the bounded contract.
      }
      throw new AuthResponseTooLarge();
    }
    chunks.push(result.value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function retryAfterSeconds(response: Response): number | null {
  if (response.status !== 429) return null;
  return response.headers.get('retry-after') === '60' ? 60 : null;
}

function retryableTransportStatus(status: number): boolean {
  return status === 429 || (status >= 500 && status <= 599);
}

function observedRetryableFailure(response: Response): AuthApiFailure {
  const retryAfter = retryAfterSeconds(response) ?? (response.status === 429 ? 60 : null);
  return new AuthApiFailure('transport', null, retryAfter, 'observed-response');
}

async function throwProblem(response: Response): Promise<never> {
  try {
    requireMediaType(response.headers.get('content-type'), PROBLEM_MEDIA_TYPE);
    const decoded = decodeAuthJson(await readBounded(response, PROBLEM_MAX_BYTES), 'problem');
    const parsed = parseAuthProblem(decoded, response.status);
    const retryAfter = retryAfterSeconds(response);
    if (parsed.code === 'AUTH_RATE_LIMITED' && retryAfter === null) {
      throw new AuthRetryAfterViolation();
    }
    throw new AuthApiFailure('problem', parsed, retryAfter);
  } catch (error) {
    if (error instanceof AuthApiFailure && error.kind === 'problem') throw error;
    if (error instanceof AuthApiFailure && error.kind === 'transport') {
      // Headers already prove that the server or edge produced a response.
      // Preserve network semantics without treating it as an unknown mutation
      // outcome that may be replayed automatically.
      if (retryableTransportStatus(response.status)) throw observedRetryableFailure(response);
      throw new AuthApiFailure('transport', null, null, 'observed-response');
    }
    if (error instanceof AuthResponseTooLarge) {
      // The streaming cap still terminates the read immediately. An observed
      // 429/5xx remains a retryable outage rather than a terminal contract
      // failure merely because an intermediary supplied an oversized page.
      if (retryableTransportStatus(response.status)) throw observedRetryableFailure(response);
      throw new AuthApiFailure('contract');
    }
    if (error instanceof AuthRetryAfterViolation) {
      if (retryableTransportStatus(response.status)) throw observedRetryableFailure(response);
      throw new AuthApiFailure('contract');
    }
    // A reverse-proxy/network boundary may produce a body that is not an auth
    // problem at all. 429/5xx still have retryable transport semantics and must
    // never become a credential-cleaning or terminal-contract decision.
    if (retryableTransportStatus(response.status)) {
      throw observedRetryableFailure(response);
    }
    throw new AuthApiFailure('contract');
  }
}

export class AuthApi {
  constructor(private readonly dependencies: AuthApiDependencies) {}

  private withDeadline<T>(
    operation: (signal: AbortSignal, observeResponse: (response: Response) => void) => Promise<T>,
  ): Promise<T> {
    const controller = new AbortController();
    let transportOutcome: AuthTransportOutcome = 'outcome-unknown';
    let observedRetryAfter: number | null = null;
    const observeResponse = (response: Response): void => {
      transportOutcome = 'observed-response';
      observedRetryAfter = retryAfterSeconds(response) ?? (response.status === 429 ? 60 : null);
    };
    let timeout: ReturnType<typeof setTimeout> | undefined;
    const deadline = new Promise<never>((_resolve, reject) => {
      timeout = globalThis.setTimeout(() => {
        // Reject first so the typed timeout wins a race with fetch's AbortError.
        reject(new AuthApiTimeoutFailure(transportOutcome, observedRetryAfter));
        controller.abort();
      }, AUTH_API_REQUEST_DEADLINE_MS);
    });
    return Promise.race([operation(controller.signal, observeResponse), deadline]).finally(() => {
      if (timeout !== undefined) globalThis.clearTimeout(timeout);
    });
  }

  private async response(path: string, init: RequestInit): Promise<Response> {
    canonicalPath(path, this.dependencies.origin());
    try {
      return await this.dependencies.fetch(path, {
        ...init,
        cache: 'no-store',
        credentials: 'same-origin',
        redirect: 'error',
      });
    } catch (error) {
      if (error instanceof AuthApiFailure) throw error;
      throw new AuthApiFailure('transport');
    }
  }

  private value<T>(
    path: string,
    init: RequestInit,
    expectedStatus: number,
    parse: (value: unknown) => T,
  ): Promise<T> {
    return this.withDeadline(async (signal, observeResponse) => {
      const response = await this.response(path, { ...init, signal });
      if (!response.ok) {
        observeResponse(response);
        return throwProblem(response);
      }
      requireMediaType(response.headers.get('content-type'), JSON_MEDIA_TYPE);
      let decoded: unknown;
      try {
        decoded = decodeAuthJson(await readBounded(response, SUCCESS_MAX_BYTES), 'success');
      } catch (error) {
        if (error instanceof AuthContractViolation || error instanceof AuthResponseTooLarge) {
          throw new AuthApiFailure('contract');
        }
        throw error;
      }
      if (response.status !== expectedStatus) throw new AuthApiFailure('contract');
      try {
        return parse(decoded);
      } catch (error) {
        if (error instanceof AuthContractViolation) throw new AuthApiFailure('contract');
        throw error;
      }
    });
  }

  private empty(path: string, init: RequestInit, expectedStatus = 204): Promise<void> {
    return this.withDeadline(async (signal, observeResponse) => {
      const response = await this.response(path, { ...init, signal });
      if (!response.ok) {
        observeResponse(response);
        return throwProblem(response);
      }
      let bytes: Uint8Array;
      try {
        bytes = await readBounded(response, 0);
      } catch (error) {
        if (error instanceof AuthResponseTooLarge) throw new AuthApiFailure('contract');
        throw error;
      }
      if (response.status !== expectedStatus || bytes.byteLength !== 0) {
        throw new AuthApiFailure('contract');
      }
    });
  }

  private csrf(): string {
    return readCsrfCookie(this.dependencies.cookieHeader());
  }

  csrfSnapshot(): string {
    return this.csrf();
  }

  bootstrap(): Promise<AuthBootstrap> {
    return this.value(
      '/api/v1/auth/bootstrap?channel=web',
      { method: 'GET', headers: { Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}` } },
      200,
      parseAuthBootstrap,
    );
  }

  continuation(): Promise<SignupContinuationState> {
    return this.value(
      '/api/v1/auth/signup-continuations/current',
      { method: 'GET', headers: { Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}` } },
      200,
      parseSignupContinuationState,
    );
  }

  me(): Promise<AuthenticatedAccount> {
    return this.value(
      '/api/v1/auth/me',
      { method: 'GET', headers: { Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}` } },
      200,
      parseAuthenticatedAccount,
    );
  }

  startLogin(returnTarget: AuthReturnTarget): Promise<LoginAttemptCreated> {
    return this.value(
      '/api/v1/auth/kakao/login-attempts',
      {
        method: 'POST',
        headers: jsonHeaders(this.csrf()),
        body: JSON.stringify({ channel: 'web', returnTarget }),
      },
      201,
      parseLoginAttemptCreated,
    );
  }

  completeSignup(policyAcceptance: AuthPolicyAcceptance): Promise<AuthenticatedAccount> {
    return this.value(
      '/api/v1/auth/signup-continuations/complete',
      {
        method: 'POST',
        headers: jsonHeaders(this.csrf()),
        body: JSON.stringify({ channel: 'web', policyAcceptance }),
      },
      200,
      parseAuthenticatedAccount,
    );
  }

  replaySignup(): Promise<AuthenticatedAccount> {
    return this.value(
      '/api/v1/auth/signup-continuations/complete',
      {
        method: 'POST',
        headers: jsonHeaders(this.csrf()),
        body: JSON.stringify({ channel: 'web', mode: 'replay' }),
      },
      200,
      parseAuthenticatedAccount,
    );
  }

  cancelSignup(): Promise<void> {
    return this.empty('/api/v1/auth/signup-continuations/cancel', {
      method: 'POST',
      headers: jsonHeaders(this.csrf()),
      body: JSON.stringify({ channel: 'web' }),
    });
  }

  refresh(requestId: string): Promise<AuthenticatedAccount> {
    return this.value(
      '/api/v1/auth/session/refresh',
      {
        method: 'POST',
        headers: {
          Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
          'X-PinPop-CSRF': this.csrf(),
          'X-PinPop-Refresh-Request-Id': requestId,
        },
      },
      200,
      parseAuthenticatedAccount,
    );
  }

  rebindCsrf(): Promise<void> {
    return this.empty('/api/v1/auth/csrf', {
      method: 'POST',
      headers: {
        Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
        'X-PinPop-CSRF-Rebind': '1',
      },
    });
  }

  acceptPolicy(policyAcceptance: AuthPolicyAcceptance): Promise<void> {
    return this.empty('/api/v1/auth/policy-acceptances', {
      method: 'POST',
      headers: jsonHeaders(this.csrf()),
      body: JSON.stringify(policyAcceptance),
    });
  }

  logout(scope: 'current' | 'all'): Promise<void> {
    const path = scope === 'current' ? '/api/v1/auth/sessions/current' : '/api/v1/auth/sessions';
    return this.empty(path, {
      method: 'DELETE',
      headers: {
        Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
        'X-PinPop-CSRF': this.csrf(),
      },
    });
  }

  withdraw(confirmedCsrf: string): Promise<204 | AccountDeletionAccepted | AccountDeletionProviderActionRequired> {
    const path = '/api/v1/auth/account';
    return this.withDeadline(async (signal, observeResponse) => {
      const response = await this.response(path, {
        method: 'DELETE',
        // Keep the destructive request bound to the exact session-visible CSRF
        // that was revalidated before confirmation. A later cross-tab cookie
        // rotation must fail R38 instead of silently retargeting the DELETE.
        headers: jsonHeaders(confirmedCsrf),
        body: JSON.stringify({ confirmed: true }),
        signal,
      });
      if (!response.ok) {
        observeResponse(response);
        return throwProblem(response);
      }
      if (response.status === 204) {
        try {
          if ((await readBounded(response, 0)).byteLength !== 0) {
            throw new AuthApiFailure('contract');
          }
        } catch (error) {
          if (error instanceof AuthResponseTooLarge) throw new AuthApiFailure('contract');
          throw error;
        }
        return 204;
      }
      if (response.status !== 200 && response.status !== 202) throw new AuthApiFailure('contract');
      requireMediaType(response.headers.get('content-type'), JSON_MEDIA_TYPE);
      try {
        return (response.status === 200 ? parseAccountDeletionProviderActionRequired : parseAccountDeletionAccepted)(
          decodeAuthJson(await readBounded(response, SUCCESS_MAX_BYTES), 'success'),
        );
      } catch (error) {
        if (error instanceof AuthApiFailure && error.kind === 'transport') throw error;
        throw new AuthApiFailure('contract');
      }
    });
  }
}

export function createBrowserAuthApi(): AuthApi {
  return new AuthApi({
    fetch: window.fetch.bind(window),
    cookieHeader: () => document.cookie,
    origin: () => window.location.origin,
  });
}

export function isAuthProblem<C extends AuthProblem['code']>(
  failure: unknown,
  code: C,
): failure is AuthApiFailure & { readonly problem: AuthProblem & { readonly code: C } };
export function isAuthProblem(
  failure: unknown,
): failure is AuthApiFailure & { readonly problem: AuthProblem };
export function isAuthProblem(
  failure: unknown,
  code?: AuthProblem['code'],
): failure is AuthApiFailure & { readonly problem: AuthProblem } {
  return (
    failure instanceof AuthApiFailure &&
    failure.kind === 'problem' &&
    failure.problem !== null &&
    (code === undefined || failure.problem.code === code)
  );
}
