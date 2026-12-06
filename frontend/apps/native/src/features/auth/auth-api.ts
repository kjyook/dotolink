import {
  AUTH_ACCESS_TOKEN_PREFIX,
  AuthContractViolation,
  decodeAuthJson,
  parseAccountDeletionAccepted,
  parseAccountDeletionProviderActionRequired,
  parseAppleAuthBootstrap,
  parseAppleLoginAttemptCreated,
  parseAppleLoginCompleteRequest,
  parseAppleLoginCompleted,
  parseAuthBootstrap,
  parseKakaoNativeCapabilities,
  parseKakaoNativeLoginAttemptCreated,
  parseKakaoNativeLoginCompleteRequest,
  parseKakaoNativeLoginCompleted,
  type KakaoNativeCapabilities,
  type KakaoNativeLoginAttemptCreated,
  type KakaoNativeLoginCompleteRequest,
  type KakaoNativeLoginCompleted,
  parseAuthProblem,
  parseAuthenticatedAccount,
  parseLoginAttemptCreated,
  parseNativeSessionTokens,
  type AccountDeletionAccepted,
  type AccountDeletionProviderActionRequired,
  type AppleLoginAttemptCreated,
  type AppleLoginCompleteRequest,
  type AppleLoginCompleted,
  type AuthBootstrap,
  type AuthPolicyAcceptance,
  type AuthProblem,
  type AuthReturnTarget,
  type AuthenticatedAccount,
  type LoginAttemptCreated,
  type NativeSessionTokens,
} from '@pinpop/shared';

import { requireNormalizedOrigin } from './auth-url';

const JSON_MEDIA_TYPE = 'application/json';
const PROBLEM_MEDIA_TYPE = 'application/problem+json';
const AUTH_PREFIX = '/api/v1/auth/';
const SUCCESS_MAX_BYTES = 32 * 1_024;
const PROBLEM_MAX_BYTES = 8 * 1_024;
const ACCESS_TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;

export const NATIVE_AUTH_API_DEADLINE_MS = 8_000;

export type NativeAuthApiFailureKind = 'problem' | 'contract' | 'transport';
export type NativeAuthTransportOutcome = 'outcome-unknown' | 'observed-response';

export class NativeAuthApiFailure extends Error {
  constructor(
    readonly kind: NativeAuthApiFailureKind,
    readonly problem: AuthProblem | null = null,
    readonly retryAfterSeconds: number | null = null,
    readonly transportOutcome: NativeAuthTransportOutcome | null = kind === 'transport'
      ? 'outcome-unknown'
      : null,
  ) {
    super('Authentication request failed');
    this.name = 'NativeAuthApiFailure';
  }
}

export class NativeAuthApiTimeoutFailure extends NativeAuthApiFailure {
  constructor(transportOutcome: NativeAuthTransportOutcome, retryAfterSeconds: number | null) {
    super('transport', null, retryAfterSeconds, transportOutcome);
    this.name = 'NativeAuthApiTimeoutFailure';
  }
}

class NativeAuthResponseTooLarge extends Error {}

export function isOutcomeUnknownNativeAuthFailure(error: unknown): error is NativeAuthApiFailure {
  return (
    error instanceof NativeAuthApiFailure &&
    error.kind === 'transport' &&
    error.transportOutcome === 'outcome-unknown'
  );
}

export function isNativeAuthProblem<C extends AuthProblem['code']>(
  error: unknown,
  code: C,
): error is NativeAuthApiFailure & { readonly problem: AuthProblem & { readonly code: C } };
export function isNativeAuthProblem(
  error: unknown,
): error is NativeAuthApiFailure & { readonly problem: AuthProblem };
export function isNativeAuthProblem(
  error: unknown,
  code?: AuthProblem['code'],
): error is NativeAuthApiFailure & { readonly problem: AuthProblem } {
  return (
    error instanceof NativeAuthApiFailure &&
    error.kind === 'problem' &&
    error.problem !== null &&
    (code === undefined || error.problem.code === code)
  );
}

export interface NativeAuthApiDependencies {
  readonly fetch: typeof fetch;
  readonly apiOrigin: string;
}

// Auth R15 permits exactly one optional UTF-8 charset parameter. Private
// resource adapters share this check only for their Auth-problem namespace.
export function requireNativeAuthMediaType(value: string | null, expected: string): void {
  if (value === null) throw new NativeAuthApiFailure('contract');
  const parts = value.split(';').map((part) => part.trim());
  if (parts[0]?.toLowerCase() !== expected) throw new NativeAuthApiFailure('contract');
  if (parts.length === 1) return;
  if (parts.length !== 2 || !/^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? '')) {
    throw new NativeAuthApiFailure('contract');
  }
}

function retryAfterSeconds(response: Response): number | null {
  if (response.status !== 429) return null;
  if (response.headers.get('retry-after') !== '60') {
    throw new NativeAuthApiFailure('contract');
  }
  return 60;
}

function retryableTransportStatus(status: number): boolean {
  return status === 429 || (status >= 500 && status <= 599);
}

function observedRetryableFailure(response: Response): NativeAuthApiFailure {
  return new NativeAuthApiFailure(
    'transport',
    null,
    retryAfterSeconds(response),
    'observed-response',
  );
}

/** A proxy's HTML/error page is an observed failed exchange, never an auth decision. */
function requireAuthResponseMediaType(response: Response, expected: string): void {
  const value = response.headers.get('content-type');
  const media = value?.split(';')[0]?.trim().toLowerCase();
  if (media !== JSON_MEDIA_TYPE && media !== PROBLEM_MEDIA_TYPE)
    throw new NativeAuthApiFailure('transport', null, null, 'observed-response');
  requireNativeAuthMediaType(value, expected);
}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  const length = response.headers.get('content-length');
  if (length !== null && (!/^\d+$/.test(length) || Number(length) > maximum)) {
    throw new NativeAuthResponseTooLarge();
  }
  if (response.body !== null && typeof response.body.getReader === 'function') {
    const reader = response.body.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    while (true) {
      let result: ReadableStreamReadResult<Uint8Array>;
      try {
        result = await reader.read();
      } catch {
        throw new NativeAuthApiFailure('transport');
      }
      if (result.done) break;
      total += result.value.byteLength;
      if (total > maximum) {
        try {
          await reader.cancel();
        } catch {
          // The bounded contract already rejected this response.
        }
        throw new NativeAuthResponseTooLarge();
      }
      chunks.push(result.value);
    }
    const bytes = new Uint8Array(total);
    let offset = 0;
    chunks.forEach((chunk) => {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    });
    return bytes;
  }
  try {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > maximum) throw new NativeAuthResponseTooLarge();
    return bytes;
  } catch (error) {
    if (error instanceof NativeAuthResponseTooLarge) throw error;
    throw new NativeAuthApiFailure('transport');
  }
}

async function throwProblem(response: Response): Promise<never> {
  try {
    requireAuthResponseMediaType(response, PROBLEM_MEDIA_TYPE);
    const problem = parseAuthProblem(
      decodeAuthJson(await readBounded(response, PROBLEM_MAX_BYTES), 'problem'),
      response.status,
    );
    const retryAfter = retryAfterSeconds(response);
    throw new NativeAuthApiFailure('problem', problem, retryAfter);
  } catch (error) {
    if (error instanceof NativeAuthApiFailure && error.kind === 'problem') throw error;
    if (retryableTransportStatus(response.status)) throw observedRetryableFailure(response);
    if (error instanceof NativeAuthApiFailure && error.kind === 'transport') {
      throw new NativeAuthApiFailure('transport', null, null, 'observed-response');
    }
    throw new NativeAuthApiFailure('contract');
  }
}

function accessHeader(accessToken: string): string {
  if (
    !accessToken.startsWith(AUTH_ACCESS_TOKEN_PREFIX) ||
    !ACCESS_TOKEN.test(accessToken.slice(AUTH_ACCESS_TOKEN_PREFIX.length))
  ) {
    throw new NativeAuthApiFailure('contract');
  }
  return `Bearer ${accessToken}`;
}

export class NativeAuthApi {
  private readonly origin: string;

  constructor(private readonly dependencies: NativeAuthApiDependencies) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  private withDeadline<T>(
    operation: (signal: AbortSignal, observe: (response: Response) => void) => Promise<T>,
  ): Promise<T> {
    const controller = new AbortController();
    let status: number | null = null;
    let retryAfter: number | null = null;
    const observe = (response: Response): void => {
      status = response.status;
      retryAfter = retryAfterSeconds(response);
    };
    let timeout: ReturnType<typeof setTimeout> | undefined;
    const deadline = new Promise<never>((_resolve, reject) => {
      timeout = globalThis.setTimeout(() => {
        // A 2xx whose body has not completed still has an unknown mutation result and may
        // use the same ticket/verifier or refresh request replay. A non-2xx status is observed.
        reject(
          new NativeAuthApiTimeoutFailure(
            status === null || (status >= 200 && status <= 299)
              ? 'outcome-unknown'
              : 'observed-response',
            retryAfter,
          ),
        );
        controller.abort();
      }, NATIVE_AUTH_API_DEADLINE_MS);
    });
    return Promise.race([operation(controller.signal, observe), deadline]).finally(() => {
      if (timeout !== undefined) globalThis.clearTimeout(timeout);
    });
  }

  private resolve(path: string): string {
    if (!path.startsWith(AUTH_PREFIX)) throw new NativeAuthApiFailure('contract');
    const resolved = new URL(path, this.origin);
    if (
      resolved.origin !== this.origin ||
      `${resolved.pathname}${resolved.search}` !== path ||
      resolved.hash !== '' ||
      resolved.username !== '' ||
      resolved.password !== ''
    ) {
      throw new NativeAuthApiFailure('contract');
    }
    return resolved.href;
  }

  private async response(path: string, init: RequestInit): Promise<Response> {
    const target = this.resolve(path);
    try {
      const response = await this.dependencies.fetch(target, {
        ...init,
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
      });
      if (response.redirected || (response.url !== '' && response.url !== target)) {
        throw new NativeAuthApiFailure('contract');
      }
      return response;
    } catch (error) {
      if (error instanceof NativeAuthApiFailure) throw error;
      throw new NativeAuthApiFailure('transport');
    }
  }

  private value<T>(
    path: string,
    init: RequestInit,
    expectedStatus: number,
    parse: (value: unknown) => T,
    notFound?: () => T,
  ): Promise<T> {
    return this.withDeadline(async (signal, observe) => {
      const response = await this.response(path, { ...init, signal });
      observe(response);
      if (response.status === 404 && notFound !== undefined) {
        void response.body?.cancel().catch(() => undefined);
        return notFound();
      }
      if (!response.ok) return throwProblem(response);
      requireAuthResponseMediaType(response, JSON_MEDIA_TYPE);
      if (response.status !== expectedStatus) throw new NativeAuthApiFailure('contract');
      let decoded: unknown;
      try {
        decoded = decodeAuthJson(await readBounded(response, SUCCESS_MAX_BYTES), 'success');
      } catch (error) {
        if (error instanceof NativeAuthApiFailure && error.kind === 'transport') {
          // A successful mutation whose entity stream was interrupted is exactly the
          // response-unknown class. Runtime retry keeps the original operation pair.
          throw new NativeAuthApiFailure('transport', null, null, 'outcome-unknown');
        }
        if (error instanceof NativeAuthResponseTooLarge || error instanceof AuthContractViolation) {
          throw new NativeAuthApiFailure('contract');
        }
        throw error;
      }
      try {
        return parse(decoded);
      } catch (error) {
        if (error instanceof AuthContractViolation) throw new NativeAuthApiFailure('contract');
        throw error;
      }
    });
  }

  private empty(path: string, init: RequestInit): Promise<void> {
    return this.withDeadline(async (signal, observe) => {
      const response = await this.response(path, { ...init, signal });
      observe(response);
      if (!response.ok) return throwProblem(response);
      if (response.status !== 204) {
        requireAuthResponseMediaType(response, JSON_MEDIA_TYPE);
        throw new NativeAuthApiFailure('contract');
      }
      try {
        if ((await readBounded(response, 0)).byteLength !== 0) {
          throw new NativeAuthApiFailure('contract');
        }
      } catch (error) {
        if (error instanceof NativeAuthApiFailure && error.kind === 'transport') {
          throw new NativeAuthApiFailure('transport', null, null, 'outcome-unknown');
        }
        if (error instanceof NativeAuthResponseTooLarge) {
          throw new NativeAuthApiFailure('contract');
        }
        throw error;
      }
    });
  }

  private jsonHeaders(accessToken?: string): HeadersInit {
    return {
      Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
      'Content-Type': JSON_MEDIA_TYPE,
      ...(accessToken === undefined ? {} : { Authorization: accessHeader(accessToken) }),
    };
  }

  private emptyHeaders(accessToken?: string): HeadersInit {
    return {
      Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
      ...(accessToken === undefined ? {} : { Authorization: accessHeader(accessToken) }),
    };
  }

  bootstrap(): Promise<AuthBootstrap> {
    return this.value(
      '/api/v1/auth/bootstrap?channel=native',
      { method: 'GET', headers: this.emptyHeaders() },
      200,
      parseAuthBootstrap,
    );
  }

  appleBootstrap(): Promise<AuthBootstrap> {
    return this.value(
      '/api/v1/auth/apple/bootstrap',
      { method: 'GET', headers: this.emptyHeaders() },
      200,
      parseAppleAuthBootstrap,
    );
  }

  startAppleLogin(
    returnTarget: AuthReturnTarget,
    nativeTicketChallenge: string,
  ): Promise<AppleLoginAttemptCreated> {
    return this.value(
      '/api/v1/auth/apple/login-attempts',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify({ channel: 'native', returnTarget, nativeTicketChallenge }),
      },
      201,
      parseAppleLoginAttemptCreated,
    );
  }

  completeAppleLogin(request: AppleLoginCompleteRequest): Promise<AppleLoginCompleted> {
    return this.value(
      '/api/v1/auth/apple/login-attempts/complete',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify(parseAppleLoginCompleteRequest(request)),
      },
      200,
      parseAppleLoginCompleted,
    );
  }

  supportsKakaoNativeLogin(): boolean { return this.origin.startsWith('https://'); }

  kakaoNativeCapabilities(): Promise<KakaoNativeCapabilities> {
    return this.value('/api/v1/auth/kakao/native-capabilities',
      { method: 'GET', headers: this.emptyHeaders() }, 200, parseKakaoNativeCapabilities,
      () => ({ schemaVersion: '1', provider: 'kakao', enabled: false }));
  }

  startKakaoNativeLogin(returnTarget: AuthReturnTarget, nativeTicketChallenge: string): Promise<KakaoNativeLoginAttemptCreated> {
    if (!this.supportsKakaoNativeLogin()) throw new NativeAuthApiFailure('contract');
    return this.value('/api/v1/auth/kakao/native-login-attempts', {
      method: 'POST', headers: this.jsonHeaders(),
      body: JSON.stringify({ channel: 'native', returnTarget, nativeTicketChallenge }),
    }, 201, parseKakaoNativeLoginAttemptCreated);
  }

  completeKakaoNativeLogin(request: KakaoNativeLoginCompleteRequest): Promise<KakaoNativeLoginCompleted> {
    if (!this.supportsKakaoNativeLogin()) throw new NativeAuthApiFailure('contract');
    return this.value('/api/v1/auth/kakao/native-login-attempts/complete', {
      method: 'POST', headers: this.jsonHeaders(),
      body: JSON.stringify(parseKakaoNativeLoginCompleteRequest(request)),
    }, 200, parseKakaoNativeLoginCompleted);
  }

  startLogin(
    returnTarget: AuthReturnTarget,
    nativeTicketChallenge: string,
  ): Promise<LoginAttemptCreated> {
    return this.value(
      '/api/v1/auth/kakao/login-attempts',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify({ channel: 'native', returnTarget, nativeTicketChallenge }),
      },
      201,
      parseLoginAttemptCreated,
    );
  }

  exchangeTicket(ticket: string, verifier: string): Promise<NativeSessionTokens> {
    return this.value(
      '/api/v1/auth/native-tickets/exchange',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify({ ticket, verifier }),
      },
      200,
      parseNativeSessionTokens,
    );
  }

  completeSignup(
    signupTicket: string,
    verifier: string,
    policyAcceptance: AuthPolicyAcceptance,
  ): Promise<NativeSessionTokens> {
    return this.value(
      '/api/v1/auth/signup-continuations/complete',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify({
          channel: 'native',
          signupTicket,
          verifier,
          policyAcceptance,
        }),
      },
      200,
      parseNativeSessionTokens,
    );
  }

  cancelSignup(signupTicket: string, verifier: string): Promise<void> {
    return this.empty('/api/v1/auth/signup-continuations/cancel', {
      method: 'POST',
      headers: this.jsonHeaders(),
      body: JSON.stringify({ channel: 'native', signupTicket, verifier }),
    });
  }

  refresh(refreshToken: string, requestId: string): Promise<NativeSessionTokens> {
    return this.value(
      '/api/v1/auth/session/refresh',
      {
        method: 'POST',
        headers: this.jsonHeaders(),
        body: JSON.stringify({ refreshToken, requestId }),
      },
      200,
      parseNativeSessionTokens,
    );
  }

  confirm(accessToken: string): Promise<void> {
    return this.empty('/api/v1/auth/native-sessions/confirm', {
      method: 'POST',
      headers: this.emptyHeaders(accessToken),
    });
  }

  me(accessToken: string): Promise<AuthenticatedAccount> {
    return this.value(
      '/api/v1/auth/me',
      { method: 'GET', headers: this.emptyHeaders(accessToken) },
      200,
      parseAuthenticatedAccount,
    );
  }

  acceptPolicy(accessToken: string, acceptance: AuthPolicyAcceptance): Promise<void> {
    return this.empty('/api/v1/auth/policy-acceptances', {
      method: 'POST',
      headers: this.jsonHeaders(accessToken),
      body: JSON.stringify(acceptance),
    });
  }

  logout(accessToken: string, scope: 'current' | 'all'): Promise<void> {
    const path = scope === 'current' ? '/api/v1/auth/sessions/current' : '/api/v1/auth/sessions';
    return this.empty(path, {
      method: 'DELETE',
      headers: this.emptyHeaders(accessToken),
    });
  }

  withdraw(
    accessToken: string,
  ): Promise<204 | AccountDeletionAccepted | AccountDeletionProviderActionRequired> {
    return this.withDeadline(async (signal, observe) => {
      const response = await this.response('/api/v1/auth/account', {
        method: 'DELETE',
        headers: this.jsonHeaders(accessToken),
        body: JSON.stringify({ confirmed: true }),
        signal,
      });
      observe(response);
      if (!response.ok) return throwProblem(response);
      if (response.status === 204) {
        try {
          if ((await readBounded(response, 0)).byteLength !== 0) {
            throw new NativeAuthApiFailure('contract');
          }
        } catch (error) {
          if (error instanceof NativeAuthApiFailure && error.kind === 'transport') {
            throw new NativeAuthApiFailure('transport', null, null, 'outcome-unknown');
          }
          if (error instanceof NativeAuthResponseTooLarge) {
            throw new NativeAuthApiFailure('contract');
          }
          throw error;
        }
        return 204;
      }
      requireAuthResponseMediaType(response, JSON_MEDIA_TYPE);
      if (response.status !== 202 && response.status !== 200)
        throw new NativeAuthApiFailure('contract');
      try {
        return (
          response.status === 200
            ? parseAccountDeletionProviderActionRequired
            : parseAccountDeletionAccepted
        )(decodeAuthJson(await readBounded(response, SUCCESS_MAX_BYTES), 'success'));
      } catch (error) {
        if (error instanceof NativeAuthApiFailure && error.kind === 'transport') {
          throw new NativeAuthApiFailure('transport', null, null, 'outcome-unknown');
        }
        throw new NativeAuthApiFailure('contract');
      }
    });
  }
}
