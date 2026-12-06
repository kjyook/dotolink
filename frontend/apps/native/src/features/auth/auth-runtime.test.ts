import {naverDetailResult,naverCardId,naverEpoch,naverLibrary} from './naver-direct-test-fixtures';
import { imageTestId, imageTestValue } from './place-images-test-fixtures';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
  type AuthProblemCode,
  type AuthReturnTarget,
  type NativeSessionTokens,
  type SavedPlaceCardBatchRequest,
} from '@pinpop/shared';

import { NativeAuthApiFailure, type NativeAuthApi } from './auth-api';
import type { NativeAuthCryptoPort } from './auth-crypto';
import {
  NativeAuthRuntime,
  type NativeAuthBrowserPort,
  type NativeSavedPlaceDetailRequestOwner,
} from './auth-runtime';
import { NativeSavedPlaceCardDetailRequestAborted } from './saved-place-card-detail-request';
import { AuthenticatedNativeSavedPlaceFavoriteRequester } from './saved-place-library-ux-request/request';
import { AuthenticatedNativeCourseScheduleRequester } from './course-schedule-request/request';
import { AuthenticatedNativeRecommendationRequester } from './recommendation-request/request';
import { AuthenticatedNativePreferenceRequester } from './recommendation-preference-request/request';
import {
  courseTestReads,
  courseTestMutations,
  courseTestResponse,
} from './course-schedule-request/request-fixtures';
import { SAVED_PLACE_COURSE_MUTATION_STATUS } from '@pinpop/shared/saved-place-course';
import {
  NATIVE_AUTH_INSTALL_MARKER_KEY,
  NATIVE_AUTH_INSTALL_MARKER_VALUE,
  NATIVE_AUTH_VAULT_KEY,
  NativeAuthVault,
  type NativeInstallMarkerPort,
  type NativeSecureStorePort,
} from './auth-vault';

const NOW = Date.parse('2026-08-15T07:30:00Z');
const OPAQUE = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const SECOND_OPAQUE = 'dGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const MEMBERSHIP_TICKET = `pp_nt_v1.${OPAQUE}`;
const SIGNUP_TICKET = `pp_sc_v1.${OPAQUE}`;
const TOKENS: NativeSessionTokens = {
  kind: 'session-issued',
  accessToken: `pp_at_v1.${OPAQUE}`,
  accessExpiresAt: '2026-08-15T07:45:00Z',
  refreshToken: `pp_rt_v1.${OPAQUE}`,
  refreshIdleExpiresAt: '2026-08-22T07:30:00Z',
  sessionAbsoluteExpiresAt: '2026-09-14T07:30:00Z',
};
const SECOND_TOKENS: NativeSessionTokens = {
  ...TOKENS,
  accessToken: `pp_at_v1.${SECOND_OPAQUE}`,
  refreshToken: `pp_rt_v1.${SECOND_OPAQUE}`,
};
const THIRD_OPAQUE = `e${SECOND_OPAQUE.slice(1)}`;
const THIRD_TOKENS: NativeSessionTokens = {
  ...TOKENS,
  accessToken: `pp_at_v1.${THIRD_OPAQUE}`,
  refreshToken: `pp_rt_v1.${THIRD_OPAQUE}`,
};
const BOOTSTRAP = {
  schemaVersion: '1' as const,
  provider: 'kakao' as const,
  enabled: true as const,
  policy: {
    termsVersion: '2026-08-01',
    privacyVersion: '2026-08-01',
    termsPath: '/legal/terms/2026-08-01',
    privacyPath: '/legal/privacy/2026-08-01',
  },
  channelReady: true as const,
};
const ACCOUNT = {
  schemaVersion: '1' as const,
  state: 'authenticated' as const,
  provider: 'kakao' as const,
  policyAcceptanceRequired: false,
};
const SAVED_PLACE_REQUEST: SavedPlaceCardBatchRequest = Object.freeze({
  saveProof: `ppsp1.fixture.${'A'.repeat(16)}.${'A'.repeat(23)}`,
  selectedCandidateIds: Object.freeze(['kc-1-1']),
  idempotencyKey: '10000000-0000-4000-8000-000000000150',
});
const DETAIL_CARD_ID = '10000000-0000-4000-8000-000000000149';
const DETAIL_PATH = `/api/v2/saved-place-cards/${DETAIL_CARD_ID}`;
const DETAIL_OWNER = Object.freeze(Object.create(null)) as NativeSavedPlaceDetailRequestOwner;

function problem(code: AuthProblemCode): NativeAuthApiFailure {
  const status = AUTH_PROBLEM_STATUS[code];
  if (status === null) throw new Error('callback-only code');
  return new NativeAuthApiFailure(
    'problem',
    {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status,
      code,
      retryable: AUTH_PROBLEM_RETRYABLE[code],
    },
    code === 'AUTH_RATE_LIMITED' ? 60 : null,
  );
}

interface RuntimeFixture {
  readonly apple: {
    isAvailable: ReturnType<typeof vi.fn>;
    authenticate: ReturnType<typeof vi.fn>;
    subscribeRevocation: ReturnType<typeof vi.fn>;
  };
  readonly api: {
    readonly supportsKakaoNativeLogin: ReturnType<typeof vi.fn>;
    readonly kakaoNativeCapabilities: ReturnType<typeof vi.fn>;
    readonly startKakaoNativeLogin: ReturnType<typeof vi.fn>;
    readonly completeKakaoNativeLogin: ReturnType<typeof vi.fn>;
    readonly appleBootstrap: ReturnType<typeof vi.fn>;
    readonly startAppleLogin: ReturnType<typeof vi.fn>;
    readonly completeAppleLogin: ReturnType<typeof vi.fn>;
    readonly bootstrap: ReturnType<typeof vi.fn>;
    readonly startLogin: ReturnType<typeof vi.fn>;
    readonly exchangeTicket: ReturnType<typeof vi.fn>;
    readonly completeSignup: ReturnType<typeof vi.fn>;
    readonly cancelSignup: ReturnType<typeof vi.fn>;
    readonly refresh: ReturnType<typeof vi.fn>;
    readonly confirm: ReturnType<typeof vi.fn>;
    readonly me: ReturnType<typeof vi.fn>;
    readonly acceptPolicy: ReturnType<typeof vi.fn>;
    readonly logout: ReturnType<typeof vi.fn>;
    readonly withdraw: ReturnType<typeof vi.fn>;
  };
  readonly browser: NativeAuthBrowserPort;
  readonly crypto: NativeAuthCryptoPort;
  readonly events: string[];
  readonly marker: Map<string, string>;
  readonly runtime: NativeAuthRuntime;
  readonly savedPlaceDetailRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly courseScheduleRequester: {
    readonly read: ReturnType<typeof vi.fn>;
    readonly mutate: ReturnType<typeof vi.fn>;
  };
  readonly savedPlaceRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly savedPlaceMapRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly placeImagesRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly savedPlaceWalkingRouteRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly savedPlaceFavoriteRequester: {
    readonly read: ReturnType<typeof vi.fn>;
    readonly mutate: ReturnType<typeof vi.fn>;
  };
  readonly savedPlaceVisitRequester: { readonly request: ReturnType<typeof vi.fn> };
  readonly savedPlaceLibraryRequester: {
    readonly requestRecentVisits: ReturnType<typeof vi.fn>;
    readonly requestList: ReturnType<typeof vi.fn>;
    readonly requestKeywords: ReturnType<typeof vi.fn>;
    readonly requestRemoval: ReturnType<typeof vi.fn>;
  };
  readonly secure: Map<string, string>;
  readonly vault: NativeAuthVault;
  failSecureRemove: boolean;
  failSecureWrite: boolean;
  nowMs: number;
}

async function fixture(
  callbackUri = 'https://native.pinpop.example/auth/kakao/native',
  appleLoginEnabled = false,
  placeProfile?: import('@pinpop/shared').PlaceEffectiveProfile,
  extra: Pick<import('./auth-runtime').NativeAuthRuntimeDependencies, 'preferenceRequester' | 'recommendationRequester' | 'myHomeRequester' | 'extractionJobRequester' | 'placeProducersEnabled' | 'naverDirectEnrichmentEnabled' | 'sharedEnrichmentRequester' | 'mapSearchVisitRequester' | 'supportRequester' | 'communityRequester' | 'petRequester' | 'kakao'> = {},
): Promise<RuntimeFixture> {
  const secure = new Map<string, string>();
  const marker = new Map<string, string>([
    [NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE],
  ]);
  const events: string[] = [];
  const result = {
    failSecureRemove: false,
    failSecureWrite: false,
    nowMs: NOW,
  } as RuntimeFixture;
  const secureStore: NativeSecureStorePort = {
    isAvailable: vi.fn(async () => true),
    read: vi.fn(async (key) => secure.get(key) ?? null),
    write: vi.fn(async (key, value) => {
      if (result.failSecureWrite) throw new Error('locked');
      events.push(`secure-write:${key}`);
      secure.set(key, value);
    }),
    remove: vi.fn(async (key) => {
      if (result.failSecureRemove) throw new Error('locked');
      events.push(`secure-remove:${key}`);
      secure.delete(key);
    }),
  };
  const installMarker: NativeInstallMarkerPort = {
    read: vi.fn(async (key) => marker.get(key) ?? null),
    write: vi.fn(async (key, value) => {
      marker.set(key, value);
    }),
  };
  const vault = new NativeAuthVault(secureStore, installMarker);
  const apple = {
    isAvailable: vi.fn(async () => true),
    authenticate: vi.fn(async ({ state }: { state: string; nonce: string }) => ({
      kind: 'credential' as const,
      state,
      authorizationCode: 'synthetic-code',
      identityToken: 'e30.e30.c2ln',
    })),
    subscribeRevocation: vi.fn(() => () => undefined),
  };
  const api = {
    supportsKakaoNativeLogin: vi.fn(() => true),
    kakaoNativeCapabilities: vi.fn(async () => ({ schemaVersion: '1', provider: 'kakao', enabled: true })),
    startKakaoNativeLogin: vi.fn(async () => ({
      schemaVersion: '1', provider: 'kakao', state: OPAQUE,
      authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?state=sdk-bound&code_challenge=opaque',
      expiresAt: '2026-08-15T07:40:00Z',
    })),
    completeKakaoNativeLogin: vi.fn(async () => ({
      schemaVersion: '1', kind: 'membership-ticket', ticket: MEMBERSHIP_TICKET,
      expiresAt: '2026-08-15T07:30:30Z', returnTarget: 'me',
    })),
    appleBootstrap: vi.fn(async () => ({ ...BOOTSTRAP, provider: 'apple' as const })),
    startAppleLogin: vi.fn(async () => ({
      schemaVersion: '1' as const,
      provider: 'apple' as const,
      state: 'A'.repeat(43),
      nonce: 'B'.repeat(42) + 'A',
      expiresAt: '2026-08-15T07:40:00Z',
    })),
    completeAppleLogin: vi.fn(async () => ({
      schemaVersion: '1' as const,
      kind: 'membership-ticket' as const,
      ticket: MEMBERSHIP_TICKET,
      expiresAt: '2026-08-15T07:30:30Z',
      returnTarget: 'me' as const,
    })),
    bootstrap: vi.fn(async () => BOOTSTRAP),
    startLogin: vi.fn(async () => ({
      authorizationUrl:
        'https://kauth.kakao.com/oauth/authorize?state=opaque&code_challenge=opaque',
      expiresAt: '2026-08-15T07:40:00Z',
    })),
    exchangeTicket: vi.fn(async () => TOKENS),
    completeSignup: vi.fn(async () => TOKENS),
    cancelSignup: vi.fn(async () => undefined),
    refresh: vi.fn(async () => TOKENS),
    confirm: vi.fn(async () => {
      events.push('api-confirm');
    }),
    me: vi.fn(async () => ACCOUNT),
    acceptPolicy: vi.fn(async () => undefined),
    logout: vi.fn(async () => undefined),
    withdraw: vi.fn(async () => 204 as const),
  };
  const browser: NativeAuthBrowserPort = {
    openAuthorization: vi.fn(async () => 'opened' as const),
    dismissAuthorization: vi.fn(async () => undefined),
    openPolicy: vi.fn(async () => undefined),
  };
  const crypto: NativeAuthCryptoPort = {
    randomBytes: vi.fn(async (length) => new Uint8Array(length)),
    sha256: vi.fn(async (bytes: Uint8Array) => {
      let accumulator = 17;
      bytes.forEach((byte) => {
        accumulator = (accumulator * 31 + byte) & 0xff;
      });
      return Uint8Array.from({ length: 32 }, (_, index) => (accumulator + index * 13) & 0xff);
    }),
  };
  const savedPlaceRequester = { request: vi.fn() };
  const courseScheduleRequester = { read: vi.fn(), mutate: vi.fn() };
  const savedPlaceDetailRequester = { request: vi.fn() };
  const savedPlaceMapRequester = { request: vi.fn() };
  const placeImagesRequester = { request: vi.fn() };
  const savedPlaceWalkingRouteRequester = { request: vi.fn() };
  const savedPlaceFavoriteRequester = { read: vi.fn(), mutate: vi.fn() };
  const savedPlaceVisitRequester = { request: vi.fn() };
  const savedPlaceLibraryRequester = {
    requestRecentVisits: vi.fn(),
    requestList: vi.fn(),
    requestKeywords: vi.fn(),
    requestRemoval: vi.fn(),
  };
  const runtime = new NativeAuthRuntime({
    ...extra,
    placeProfile,
    apple,
    appleLoginEnabled,
    api: api as unknown as NativeAuthApi,
    browser,
    crypto,
    callbackUri,
    now: () => result.nowMs,
    savedPlaceRequester: savedPlaceRequester as never,
    courseScheduleRequester: courseScheduleRequester as never,
    savedPlaceDetailRequester: savedPlaceDetailRequester as never,
    savedPlaceMapRequester: savedPlaceMapRequester as never,
    placeImagesRequester: placeImagesRequester as never,
    savedPlaceWalkingRouteRequester: savedPlaceWalkingRouteRequester as never,
    savedPlaceFavoriteRequester: savedPlaceFavoriteRequester as never,
    savedPlaceVisitRequester: savedPlaceVisitRequester as never,
    savedPlaceLibraryRequester: savedPlaceLibraryRequester as never,
    vault,
    webOrigin: 'https://pinpop.example',
  });
  Object.assign(result, {
    apple,
    api,
    browser,
    crypto,
    events,
    marker,
    runtime,
    savedPlaceDetailRequester,
    savedPlaceMapRequester,
    placeImagesRequester,
    savedPlaceWalkingRouteRequester,
    savedPlaceFavoriteRequester,
    savedPlaceVisitRequester,
    savedPlaceLibraryRequester,
    savedPlaceRequester,
    courseScheduleRequester,
    secure,
    vault,
  });
  return result;
}

async function openLogin(subject: RuntimeFixture): Promise<void> {
  await subject.runtime.boot();
  await subject.runtime.startLogin('me');
}

it('configures ordinary enrichment observation with import UI disabled and fences it on logout', async () => {
  const subject = await fixture(undefined, false, 'NAVER_V1');
  const fetch = vi.fn();
  subject.runtime.configureEnrichmentIntents({ apiOrigin: 'https://api.pinpop.example', fetch });
  const client = subject.runtime.enrichmentIntents;
  expect(client).toBeDefined();expect(subject.runtime.getNaverImportEnabled()).toBe(false);
  subject.runtime.configureEnrichmentIntents({ apiOrigin: 'https://api.pinpop.example', fetch });
  expect(subject.runtime.enrichmentIntents).toBe(client);
  await openLogin(subject);await subject.runtime.handleLink(membershipLink());
  client?.syncOwner();client?.setForeground(false);
  expect(fetch).not.toHaveBeenCalled();
  subject.runtime.invalidatePrincipalBindings();client?.syncOwner();
  expect(client?.getSnapshot()).toEqual({});
});

it.each(['overlay', 'background', 'refresh'] as const)('defers an acknowledged iOS import across %s and delivers it once', async (block) => {
  const subject = await fixture(undefined, false, 'NAVER_V1');
  subject.runtime.configureNaverImport({ apiOrigin: 'https://api.pinpop.example', fetch: vi.fn() });
  await openLogin(subject);
  await subject.runtime.handleLink(membershipLink());
  let available = true;
  let lease: ReturnType<NativeAuthRuntime['invalidatePrincipalBindings']> | undefined;
  const handoff = {
    kind: 'ready' as const, url: 'https://naver.me/AbCd1234',
    createdAt: subject.nowMs, expiresAt: subject.nowMs + 900_000,
  };
  const read = vi.spyOn(subject.vault, 'consumeImportHandoff')
    .mockImplementationOnce(async (stillOwner) => {
      available = false;
      if (block === 'background') lease = subject.runtime.invalidatePrincipalBindings();
      if (block === 'refresh') {
        subject.api.refresh.mockRejectedValueOnce(new NativeAuthApiFailure('transport', null, null, 'observed-response'));
        await subject.runtime.refresh();
        expect(subject.runtime.getSnapshot()).toMatchObject({ phase: 'retryable-error', reason: 'refresh' });
      }
      return stillOwner() ? handoff : null;
    }).mockResolvedValue(null);
  const present = vi.fn(() => true);
  await subject.runtime.consumeNaverImportHandoff(() => available, present);
  expect(present).not.toHaveBeenCalled();
  if (lease !== undefined) await subject.runtime.onForeground(lease);
  if (block === 'refresh') await subject.runtime.retry();
  available = true;
  await subject.runtime.consumeNaverImportHandoff(() => available, present);
  await subject.runtime.consumeNaverImportHandoff(() => available, present);
  expect(read).toHaveBeenCalledTimes(3);
  expect(present).toHaveBeenCalledExactlyOnceWith(handoff);
});

function membershipLink(ticket = MEMBERSHIP_TICKET, returnTarget: AuthReturnTarget = 'me'): string {
  return `https://native.pinpop.example/auth/kakao/native#ticket=${ticket}&return=${returnTarget}`;
}

function signupLink(): string {
  return (
    'https://native.pinpop.example/auth/kakao/native#outcome=signup-policy-required' +
    `&signup_ticket=${SIGNUP_TICKET}` +
    '&expires_at=2026-08-15T07%3A40%3A00Z&return=me'
  );
}

describe('Native auth runtime', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('retries a locked login handoff without opening the browser before durable storage', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    subject.failSecureWrite = true;
    await subject.runtime.startLogin('me');

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'storage-unavailable',
      canRetry: true,
      canClearLocal: false,
    });
    expect(subject.browser.openAuthorization).not.toHaveBeenCalled();

    subject.failSecureWrite = false;
    await subject.runtime.retry();
    expect(subject.api.startLogin).toHaveBeenCalledTimes(2);
    expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('waiting-for-link');
  });

  it('restores a live bare handoff as an explicit restart or cancel choice', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'archive',
      '2026-08-15T07:29:59Z',
    );

    await subject.runtime.boot();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'login-recovery',
      returnTarget: 'archive',
    });

    await subject.runtime.cancelLoginRecovery();
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'cancelled' });
  });

  it('cleans a bare handoff at the exact ten-minute equality boundary on boot', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'me',
      '2026-08-15T07:20:00Z',
    );

    await subject.runtime.boot();

    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'expired' });
  });

  it('restarts a restored bare handoff only after selected local cleanup', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'map',
      '2026-08-15T07:29:59Z',
    );
    await subject.runtime.boot();
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(5));

    await subject.runtime.startLogin('map');

    expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'waiting-for-link' });
    expect(subject.vault.snapshot().handoff).toMatchObject({ returnTarget: 'map', signup: null });
    expect(subject.events.filter((event) => event.includes('secure-remove'))).toHaveLength(1);
  });

  it('expires an abandoned live handoff on foreground equality without opening OAuth again', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.nowMs += 10 * 60 * 1_000;

    await subject.runtime.onForeground();

    expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'expired' });
  });

  it('keeps a signup link open until its exact ticket and verifier are durable', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    await subject.runtime.handleLink(signupLink());

    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'storage-unavailable',
      canRetry: true,
      canClearLocal: false,
    });
    subject.failSecureWrite = false;
    await subject.runtime.retry();
    expect(subject.runtime.getSnapshot().phase).toBe('signup-policy-required');
    expect(subject.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);
    expect(subject.api.bootstrap).toHaveBeenCalledTimes(2);

    await subject.runtime.handleLink(signupLink());
    expect(subject.api.bootstrap).toHaveBeenCalledTimes(2);
  });

  it('writes the refresh successor before confirm and uses one path for every membership ticket', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());

    expect(subject.api.exchangeTicket).toHaveBeenCalledWith(
      MEMBERSHIP_TICKET,
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
    );
    expect(subject.events.slice(-2)).toEqual([
      `secure-write:${NATIVE_AUTH_VAULT_KEY}`,
      'api-confirm',
    ]);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().handoff).toBeNull();
  });

  it('captures the accepted login generation and never relabels an existing login flight', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    let resolveBootstrap!: (bootstrap: typeof BOOTSTRAP) => void;
    subject.api.bootstrap.mockImplementationOnce(
      () => new Promise<typeof BOOTSTRAP>((resolve) => (resolveBootstrap = resolve)),
    );

    const accepted = subject.runtime.startLogin('me', 17);
    const ignoredRelabel = subject.runtime.startLogin('me', 99);
    expect(ignoredRelabel).toBe(accepted);
    resolveBootstrap(BOOTSTRAP);
    await accepted;
    await subject.runtime.handleLink(membershipLink());

    expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: 17 });
  });

  it('carries the login generation through signup continuation', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);

    await subject.runtime.startLogin('me', 23);
    await subject.runtime.handleLink(signupLink());
    await subject.runtime.completeSignup(true);

    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: 23 });
  });

  it('carries the login generation through deferred policy acceptance and refresh rotation', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.me
      .mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true })
      .mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true })
      .mockResolvedValueOnce(ACCOUNT);

    await subject.runtime.startLogin('me', 31);
    await subject.runtime.handleLink(membershipLink());
    expect(onReturn).not.toHaveBeenCalled();
    subject.api.acceptPolicy.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);

    await subject.runtime.acceptCurrentPolicy(true);

    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: 31 });
  });

  it('keeps the login generation across a membership retry', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.exchangeTicket.mockRejectedValueOnce(problem('AUTH_PROVIDER_UNAVAILABLE'));

    await subject.runtime.startLogin('me', 43);
    await subject.runtime.handleLink(membershipLink());
    expect(onReturn).not.toHaveBeenCalled();
    await subject.runtime.retry();

    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2);
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: 43 });
  });

  it('emits a null generation for a handoff recovered by a new runtime process', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'archive',
      '2026-08-15T07:29:59Z',
    );
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);

    await subject.runtime.boot();
    await subject.runtime.handleLink(membershipLink(MEMBERSHIP_TICKET, 'archive'));

    expect(onReturn).toHaveBeenCalledWith({ target: 'archive', presentationGeneration: null });
  });

  it('preserves the generation when session confirmation refreshes before account load', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.confirm.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);

    await subject.runtime.startLogin('me', 47);
    await subject.runtime.handleLink(membershipLink());

    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: 47 });
  });

  it('converges duplicate cold/warm links into exactly one in-flight exchange', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let resolve!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolve = accept)),
    );

    const first = subject.runtime.handleLink(membershipLink());
    const second = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    resolve(TOKENS);
    await Promise.all([first, second]);
    await subject.runtime.handleLink(membershipLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
  });

  it('automatically replays only response-unknown with the exact same ticket and verifier', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.exchangeTicket
      .mockRejectedValueOnce(new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'))
      .mockResolvedValueOnce(TOKENS);

    await subject.runtime.handleLink(membershipLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2);
    expect(subject.api.exchangeTicket.mock.calls[0]).toEqual(
      subject.api.exchangeTicket.mock.calls[1],
    );
  });

  it('does not auto-replay an observed 5xx and preserves the selected handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.exchangeTicket.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'observed-response'),
    );

    await subject.runtime.handleLink(membershipLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff).not.toBeNull();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'membership-ticket',
    });
  });

  it('does not publish a late membership failure over a newer login handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let rejectExchange!: (error: unknown) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectExchange = reject)),
    );

    const oldExchange = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(1));
    await subject.runtime.startLogin('archive');
    const newerVerifier = subject.vault.snapshot().handoff?.verifier;
    rejectExchange(problem('AUTH_RATE_LIMITED'));
    await oldExchange;

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'waiting-for-link' });
    expect(subject.vault.snapshot().handoff).toMatchObject({
      verifier: newerVerifier,
      returnTarget: 'archive',
    });
    await subject.runtime.retry();
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
  });

  it('does not publish a late signup completion failure over a newer handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    let rejectCompletion!: (error: unknown) => void;
    subject.api.completeSignup.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectCompletion = reject)),
    );

    const completion = subject.runtime.completeSignup(true);
    await vi.waitFor(() => expect(subject.api.completeSignup).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(2));
    await subject.runtime.startLogin('archive');
    const newerVerifier = subject.vault.snapshot().handoff?.verifier;
    rejectCompletion(problem('AUTH_PROVIDER_UNAVAILABLE'));
    await completion;

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'waiting-for-link' });
    expect(subject.vault.snapshot().handoff).toMatchObject({
      verifier: newerVerifier,
      returnTarget: 'archive',
      signup: null,
    });
    await subject.runtime.retry();
    expect(subject.api.completeSignup).toHaveBeenCalledTimes(1);
  });

  it('never lets an old cancel retry target a newer signup handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    let rejectCancel!: (error: unknown) => void;
    subject.api.cancelSignup.mockImplementationOnce(
      () => new Promise<void>((_resolve, reject) => (rejectCancel = reject)),
    );

    const cancel = subject.runtime.cancelSignup();
    await vi.waitFor(() => expect(subject.api.cancelSignup).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(3));
    await subject.runtime.startLogin('archive');
    const newerVerifier = subject.vault.snapshot().handoff?.verifier;
    rejectCancel(problem('AUTH_PROVIDER_UNAVAILABLE'));
    await cancel;

    expect(subject.vault.snapshot().handoff).toMatchObject({
      verifier: newerVerifier,
      returnTarget: 'archive',
      signup: null,
    });
    await subject.runtime.retry();
    expect(subject.api.cancelSignup).toHaveBeenCalledTimes(1);
  });

  it('does not publish a late policy browser failure over a newer handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    let rejectBrowser!: (error: unknown) => void;
    vi.mocked(subject.browser.openPolicy).mockImplementationOnce(
      () => new Promise<void>((_resolve, reject) => (rejectBrowser = reject)),
    );

    const browser = subject.runtime.openPolicy('terms');
    await vi.waitFor(() => expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(4));
    await subject.runtime.startLogin('archive');
    rejectBrowser(new Error('backgrounded'));
    await browser;

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'waiting-for-link' });
    expect(subject.vault.snapshot().handoff).toMatchObject({
      returnTarget: 'archive',
      signup: null,
    });
    await subject.runtime.retry();
    expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1);
  });

  it('does not publish a late authenticated policy browser failure over a newer session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink());
    let rejectBrowser!: (error: unknown) => void;
    vi.mocked(subject.browser.openPolicy).mockImplementationOnce(
      () => new Promise<void>((_resolve, reject) => (rejectBrowser = reject)),
    );

    const browser = subject.runtime.openPolicy('privacy');
    await vi.waitFor(() => expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(6));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    rejectBrowser(new Error('backgrounded'));
    await browser;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
    await subject.runtime.retry();
    expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1);
  });

  it('blocks membership-ticket retry until the exact Retry-After deadline', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.exchangeTicket.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));

    await subject.runtime.handleLink(membershipLink());
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'retryable-error',
      reason: 'membership-ticket',
      canRetry: true,
      retryAt: NOW + 60_000,
    });
    expect(subject.vault.snapshot().handoff).not.toBeNull();

    await subject.runtime.retry();
    subject.nowMs += 59_999;
    await subject.runtime.retry();
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);

    subject.nowMs += 1;
    await subject.runtime.retry();
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('blocks signup-completion retry without deleting the selected handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    subject.api.completeSignup.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));

    await subject.runtime.completeSignup(true);
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'signup-completion',
      retryAt: NOW + 60_000,
    });
    expect(subject.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);

    await subject.runtime.retry();
    await subject.runtime.onForeground();
    expect(subject.api.completeSignup).toHaveBeenCalledTimes(1);
    subject.nowMs += 60_000;
    await subject.runtime.retry();
    expect(subject.api.completeSignup).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('blocks refresh retry while preserving the durable exact request pair', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));

    await subject.runtime.refresh();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'refresh',
      retryAt: NOW + 60_000,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: TOKENS.refreshToken,
      pendingRequestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
    });

    await subject.runtime.retry();
    await subject.runtime.refresh();
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    subject.nowMs += 60_000;
    await subject.runtime.retry();
    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('blocks authenticated account retry while retaining the durable session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));

    await subject.runtime.handleLink(membershipLink());
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'account',
      retryAt: NOW + 60_000,
    });
    expect(subject.vault.snapshot().refresh).not.toBeNull();

    await subject.runtime.retry();
    expect(subject.api.me).toHaveBeenCalledTimes(1);
    subject.nowMs += 60_000;
    await subject.runtime.retry();
    expect(subject.api.me).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('does not overwrite refresh backoff when a Bearer operation finds expired access', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));

    await subject.runtime.logout('current');

    expect(subject.api.logout).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'retryable-error',
      reason: 'refresh',
      canRetry: true,
      retryAt: subject.nowMs + 60_000,
    });
    await subject.runtime.retry();
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['rate limited', problem('AUTH_RATE_LIMITED'), null, 1],
    ['observed 503', problem('AUTH_PROVIDER_UNAVAILABLE'), null, 1],
    [
      'outcome-unknown exhaustion',
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
      2,
    ],
  ])(
    'does not let logout replay a pre-existing refresh after %s',
    async (_label, firstFailure, replayFailure, expectedRefreshCalls) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      subject.api.logout.mockClear();
      let rejectRefresh!: (error: unknown) => void;
      subject.api.refresh.mockImplementationOnce(
        () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectRefresh = reject)),
      );
      if (replayFailure !== null) subject.api.refresh.mockRejectedValueOnce(replayFailure);

      const refresh = subject.runtime.refresh();
      await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
      const logout = subject.runtime.logout('current');
      rejectRefresh(firstFailure);
      await refresh;

      await expect(logout).resolves.toEqual({ outcome: 'failed', scope: 'current' });
      expect(subject.api.refresh).toHaveBeenCalledTimes(expectedRefreshCalls);
      expect(subject.api.logout).not.toHaveBeenCalled();
      expect(subject.runtime.getSnapshot()).toMatchObject({
        phase: 'retryable-error',
        reason: 'refresh',
        retryAt: _label === 'rate limited' ? NOW + 60_000 : null,
      });
    },
  );

  it('logs out only the explicit successor after a pre-existing refresh backoff expires', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let rejectRefresh!: (error: unknown) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectRefresh = reject)),
    );

    const refresh = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    const blockedLogout = subject.runtime.logout('current');
    rejectRefresh(problem('AUTH_RATE_LIMITED'));
    await refresh;
    await blockedLogout;

    subject.nowMs += 60_000;
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.retry();
    await subject.runtime.logout('current');

    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).toHaveBeenCalledWith(SECOND_TOKENS.accessToken, 'current');
  });

  it('keeps refresh backoff in the operation ledger when another UI state intervenes', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'));
    await subject.runtime.refresh();
    await subject.runtime.startLogin('archive');
    subject.api.logout.mockClear();
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');

    await expect(subject.runtime.logout('current')).resolves.toEqual({
      outcome: 'failed',
      scope: 'current',
    });

    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'retryable-error',
      reason: 'refresh',
      canRetry: true,
      retryAt: NOW + 60_000,
    });
    expect(subject.vault.snapshot().handoff).toMatchObject({ returnTarget: 'archive' });
  });

  it('clears only the selected ticket handoff when a non-active account preserves ambient session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('me');
    subject.api.exchangeTicket.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DISABLED'));
    await subject.runtime.handleLink(
      `https://native.pinpop.example/auth/kakao/native#ticket=pp_nt_v1.${SECOND_OPAQUE}&return=me`,
    );

    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().refresh).not.toBeNull();
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('uses the original verifier for fallback signup without a second OAuth', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    expect(subject.runtime.getSnapshot()).toMatchObject({ phase: 'signup-policy-required' });

    await subject.runtime.completeSignup(true);
    expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
    expect(subject.api.completeSignup).toHaveBeenCalledWith(
      SIGNUP_TICKET,
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      {
        termsVersion: '2026-08-01',
        privacyVersion: '2026-08-01',
        accepted: true,
      },
    );
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('preserves the exact signup handoff and reloads public policy on stale version', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    subject.api.completeSignup.mockRejectedValueOnce(problem('AUTH_POLICY_VERSION_STALE'));

    await subject.runtime.completeSignup(true);
    expect(subject.api.bootstrap).toHaveBeenCalledTimes(3);
    expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);
    expect(subject.runtime.getSnapshot().phase).toBe('signup-policy-required');
  });

  it('keeps browser completion from overwriting a link that already authenticated', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    let resolveBrowser!: (result: 'opened') => void;
    (subject.browser.openAuthorization as ReturnType<typeof vi.fn>).mockImplementationOnce(
      () => new Promise<'opened'>((accept) => (resolveBrowser = accept)),
    );
    const opening = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
    await subject.runtime.handleLink(membershipLink());
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    resolveBrowser('opened');
    await opening;
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it.each(['success', 'cancelled', 'reject'] as const)(
    'starts a fresh login after logout while the previous browser later returns %s',
    async (completion) => {
      const subject = await fixture();
      type Result = Awaited<ReturnType<NativeAuthBrowserPort['openAuthorization']>>;
      let finishOld!: (result: Result) => void;
      let failOld!: (error: Error) => void;
      let finishNew!: (result: Result) => void;
      vi.mocked(subject.browser.openAuthorization)
        .mockImplementationOnce(() => new Promise((resolve, reject) => { finishOld = resolve; failOld = reject; }))
        .mockImplementationOnce(() => new Promise(resolve => { finishNew = resolve; }));
      await subject.runtime.boot();
      const old = subject.runtime.startLogin('me');
      await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
      expect(subject.runtime.startLogin('me')).toBe(old);
      await subject.runtime.handleLink(membershipLink());
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
      expect(await subject.runtime.logout('all')).toEqual({ outcome: 'completed', scope: 'all' });

      const next = subject.runtime.startLogin('me');
      await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(2));
      expect(subject.api.startLogin).toHaveBeenCalledTimes(2);
      const handoff = subject.vault.snapshot().handoff;
      if (completion === 'reject') failOld(new Error('old browser failed'));
      else finishOld(completion === 'success' ? { kind: 'callback', url: membershipLink() } : completion);
      await old;
      expect(subject.runtime.startLogin('me')).toBe(next);
      expect(subject.vault.snapshot().handoff).toEqual(handoff);
      expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);

      finishNew({ kind: 'callback', url: membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`) });
      await next;
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
      expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2);
      expect(subject.api.confirm).toHaveBeenCalledTimes(2);
    },
  );

  it('keeps a new login waiting for bootstrap when an older callback arrives', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let finishBootstrap!: (result: typeof BOOTSTRAP) => void;
    subject.api.bootstrap.mockImplementationOnce(() => new Promise(resolve => { finishBootstrap = resolve; }));
    const next = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.api.bootstrap).toHaveBeenCalledTimes(2));
    await subject.runtime.handleLink(membershipLink());
    expect(subject.browser.dismissAuthorization).not.toHaveBeenCalled();
    expect(subject.runtime.startLogin('me')).toBe(next);
    finishBootstrap(BOOTSTRAP);
    await next;
    expect(subject.api.startLogin).toHaveBeenCalledTimes(2);
    expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(2);
  });

  it('dismisses only an accepted callback and preserves authentication if dismissal fails', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink().replace('native.pinpop.example', 'untrusted.example'));
    await subject.runtime.handleLink(membershipLink(MEMBERSHIP_TICKET, 'archive'));
    await subject.runtime.handleLink('https://native.pinpop.example/auth/kakao/native#invalid');
    expect(subject.browser.dismissAuthorization).not.toHaveBeenCalled();
    vi.mocked(subject.browser.dismissAuthorization!).mockRejectedValueOnce(new Error('browser already closed'));
    await subject.runtime.handleLink(membershipLink());
    expect(subject.browser.dismissAuthorization).toHaveBeenCalledTimes(1);
    expect(subject.browser.dismissAuthorization).toHaveBeenCalledWith(
      vi.mocked(subject.browser.openAuthorization).mock.calls[0]![1],
    );
    await subject.runtime.handleLink(membershipLink());
    expect(subject.browser.dismissAuthorization).toHaveBeenCalledTimes(1);
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.api.confirm).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('reuses the durable refresh request ID across a response-unknown retry', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'me',
      '2026-08-15T07:30:00Z',
    );
    await subject.vault.saveIssuedSession(TOKENS, {
      verifier: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      signupTicket: null,
    });
    subject.api.refresh
      .mockRejectedValueOnce(new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'))
      .mockResolvedValueOnce(TOKENS);

    await subject.runtime.boot();
    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.api.refresh.mock.calls[0]).toEqual(subject.api.refresh.mock.calls[1]);
    expect(subject.api.refresh.mock.calls[0]?.[1]).toBe('pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA');
    expect(subject.vault.snapshot().refresh?.pendingRequestId).toBeNull();
  });

  it('allows only one in-flight authenticated policy acceptance', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink());
    expect(subject.runtime.getSnapshot().phase).toBe('policy-required');
    let resolve!: () => void;
    subject.api.acceptPolicy.mockImplementationOnce(
      () => new Promise<void>((accept) => (resolve = accept)),
    );

    const first = subject.runtime.acceptCurrentPolicy(true);
    const second = subject.runtime.acceptCurrentPolicy(true);
    await vi.waitFor(() => expect(subject.api.acceptPolicy).toHaveBeenCalledTimes(1));
    resolve();
    await Promise.all([first, second]);
    expect(subject.api.acceptPolicy).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('does not confirm or authenticate when the issued refresh cannot be written', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    await subject.runtime.handleLink(membershipLink());

    expect(subject.api.confirm).not.toHaveBeenCalled();
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'current');
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'storage-unavailable',
      canRetry: false,
      canClearLocal: true,
    });

    subject.failSecureWrite = false;
    await subject.runtime.retry();
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.api.confirm).not.toHaveBeenCalled();
    await subject.runtime.clearLocalSession();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('keeps exact revoke and local cleanup actions after both recovery steps fail', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));

    await subject.runtime.handleLink(membershipLink());

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'current');

    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, TOKENS.accessToken, 'current');
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(
      NATIVE_AUTH_INSTALL_MARKER_VALUE,
    );
  });

  it('never revokes twice after residual remote cleanup already succeeded', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;

    await subject.runtime.handleLink(membershipLink());

    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-storage-cleanup',
      canRetryCleanup: true,
    });

    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('keeps exact remote revoke retry after the user completes local residual cleanup', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));
    await subject.runtime.handleLink(membershipLink());

    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    await subject.runtime.clearLocalSession();

    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    await subject.runtime.retry();
    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('keeps the exact residual revoke CTA when explicit local cleanup is still locked', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));
    await subject.runtime.handleLink(membershipLink());

    await subject.runtime.clearLocalSession();

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    await subject.runtime.retry();
    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, TOKENS.accessToken, 'current');
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('publishes every residual cleanup in order before booting normal auth state', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let resolveFirst!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((resolve) => (resolveFirst = resolve)),
    );
    subject.api.logout.mockRejectedValueOnce(new Error('first offline'));

    const first = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(12));
    await subject.runtime.startLogin('me');
    resolveFirst(TOKENS);
    await first;

    let resolveSecond!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((resolve) => (resolveSecond = resolve)),
    );
    const second = subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(13));
    await subject.runtime.startLogin('me');
    const newestHandoff = subject.vault.snapshot().handoff;
    subject.api.logout.mockRejectedValueOnce(new Error('second offline'));
    resolveSecond(SECOND_TOKENS);
    await second;

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(3);
    expect(subject.api.logout).toHaveBeenNthCalledWith(3, TOKENS.accessToken, 'current');
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.vault.snapshot().handoff).toEqual(newestHandoff);

    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(4);
    expect(subject.api.logout).toHaveBeenNthCalledWith(4, SECOND_TOKENS.accessToken, 'current');
    expect(subject.vault.snapshot().handoff).toEqual(newestHandoff);
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'login-recovery', returnTarget: 'me' });
  });

  it('retains a late issued-session revoke in the ledger without clearing a newer handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let resolveExchange!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((resolve) => (resolveExchange = resolve)),
    );
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));

    const oldExchange = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(9));
    await subject.runtime.startLogin('archive');
    const newerHandoff = subject.vault.snapshot().handoff;
    resolveExchange(TOKENS);
    await oldExchange;

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.vault.snapshot().handoff).toEqual(newerHandoff);
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'current');

    await subject.runtime.onForeground();
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.vault.snapshot().handoff).toEqual(newerHandoff);

    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, TOKENS.accessToken, 'current');
    expect(subject.vault.snapshot().handoff).toEqual(newerHandoff);
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'login-recovery',
      returnTarget: 'archive',
    });
  });

  it('keeps residual recovery above newer authentication and defers return navigation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    let resolveOldExchange!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () =>
        new Promise<NativeSessionTokens>((resolve) => {
          resolveOldExchange = resolve;
        }),
    );
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));

    const oldExchange = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(10));
    await subject.runtime.startLogin('me');
    resolveOldExchange(TOKENS);
    await oldExchange;

    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(onReturn).not.toHaveBeenCalled();

    vi.mocked(subject.crypto.randomBytes).mockImplementation(async (length) =>
      new Uint8Array(length).fill(12),
    );
    subject.api.refresh.mockResolvedValueOnce(THIRD_TOKENS);
    await subject.runtime.retryResidualCleanup();

    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, TOKENS.accessToken, 'current');
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: THIRD_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: null });
  });

  it('resumes the exact return only after residual cleanup and policy acceptance', async () => {
    const subject = await fixture();
    await openLogin(subject);
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    let resolveOldExchange!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () =>
        new Promise<NativeSessionTokens>((resolve) => {
          resolveOldExchange = resolve;
        }),
    );
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));

    const oldExchange = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(13));
    await subject.runtime.startLogin('archive');
    resolveOldExchange(TOKENS);
    await oldExchange;

    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    subject.api.me
      .mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true })
      .mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`, 'archive'));

    expect(subject.runtime.getSnapshot().phase).toBe('policy-required');
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(onReturn).not.toHaveBeenCalled();

    vi.mocked(subject.crypto.randomBytes).mockImplementation(async (length) =>
      new Uint8Array(length).fill(14),
    );
    subject.api.refresh.mockResolvedValueOnce(THIRD_TOKENS);
    await subject.runtime.retryResidualCleanup();

    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot().phase).toBe('policy-required');
    expect(onReturn).not.toHaveBeenCalled();

    await subject.runtime.acceptCurrentPolicy(true);

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: THIRD_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(subject.api.startLogin).toHaveBeenCalledTimes(2);
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'archive', presentationGeneration: null });
  });

  it('carries the policy return binding across an access refresh successor', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    await subject.runtime.startLogin('archive');
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink(MEMBERSHIP_TICKET, 'archive'));
    expect(subject.runtime.getSnapshot().phase).toBe('policy-required');

    subject.api.acceptPolicy.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.api.me
      .mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true })
      .mockResolvedValueOnce(ACCOUNT);

    await subject.runtime.acceptCurrentPolicy(true);

    expect(subject.api.acceptPolicy).toHaveBeenCalledTimes(2);
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'archive', presentationGeneration: null });
  });

  it('finishes the selected residual retry when primary auth state changes in flight', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));
    await subject.runtime.handleLink(membershipLink());

    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    let resolveLogout!: () => void;
    subject.api.logout.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveLogout = resolve;
        }),
    );
    const retry = subject.runtime.retryResidualCleanup();
    await vi.waitFor(() => expect(subject.api.logout).toHaveBeenCalledTimes(2));

    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(11));
    await subject.runtime.startLogin('archive');
    const newerHandoff = subject.vault.snapshot().handoff;
    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });

    resolveLogout();
    await retry;

    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.vault.snapshot().handoff).toEqual(newerHandoff);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'login-recovery',
      returnTarget: 'archive',
    });
  });

  it('retries exact successor revoke and refresh cleanup after rotation recovery fails', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.vault.markRefreshPending('pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA', {
      refreshToken: TOKENS.refreshToken,
      pendingRequestId: null,
    });
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.api.logout.mockClear();
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));
    subject.failSecureWrite = true;
    subject.failSecureRemove = true;

    await subject.runtime.refresh();

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.api.logout).toHaveBeenCalledWith(SECOND_TOKENS.accessToken, 'current');

    subject.failSecureWrite = false;
    subject.failSecureRemove = false;
    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, SECOND_TOKENS.accessToken, 'current');
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('makes explicit local cleanup win over a deferred login operation', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    let resolveStart!: (value: { authorizationUrl: string; expiresAt: string }) => void;
    subject.api.startLogin.mockImplementationOnce(
      () =>
        new Promise<{ authorizationUrl: string; expiresAt: string }>((resolve) => {
          resolveStart = resolve;
        }),
    );

    const login = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.api.startLogin).toHaveBeenCalledTimes(1));
    await subject.runtime.clearLocalSession();
    resolveStart({
      authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?state=late&code_challenge=late',
      expiresAt: '2026-08-15T07:40:00Z',
    });
    await login;

    expect(subject.browser.openAuthorization).not.toHaveBeenCalled();
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('reloads public policy on foreground and keeps the exact signup handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    subject.api.bootstrap.mockClear();
    subject.api.bootstrap.mockResolvedValueOnce({
      ...BOOTSTRAP,
      policy: {
        termsVersion: '2026-08-15',
        privacyVersion: '2026-08-15',
        termsPath: '/legal/terms/2026-08-15',
        privacyPath: '/legal/privacy/2026-08-15',
      },
    });

    await subject.runtime.onForeground();

    expect(subject.api.bootstrap).toHaveBeenCalledTimes(1);
    expect(subject.api.completeSignup).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'signup-policy-required',
      policy: { termsVersion: '2026-08-15', privacyVersion: '2026-08-15' },
    });
    expect(subject.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);
  });

  it('does not let a late foreground bootstrap overwrite completed signup', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    let resolve!: (value: typeof BOOTSTRAP) => void;
    subject.api.bootstrap.mockImplementationOnce(
      () => new Promise<typeof BOOTSTRAP>((accept) => (resolve = accept)),
    );

    const foreground = subject.runtime.onForeground();
    await vi.waitFor(() => expect(subject.api.bootstrap).toHaveBeenCalledTimes(3));
    await subject.runtime.completeSignup(true);
    resolve(BOOTSTRAP);
    await foreground;

    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    expect(subject.vault.snapshot().handoff).toBeNull();
  });

  it('self-aborts a late membership session without overwriting a newer handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let resolve!: (tokens: NativeSessionTokens) => void;
    subject.api.exchangeTicket.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolve = accept)),
    );

    const exchange = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await subject.vault.saveLoginHandoff(newer, 'archive', '2026-08-15T07:31:00Z');
    resolve(SECOND_TOKENS);
    await exchange;

    expect(subject.api.logout).toHaveBeenCalledWith(SECOND_TOKENS.accessToken, 'current');
    expect(subject.api.confirm).not.toHaveBeenCalled();
    expect(subject.vault.snapshot()).toMatchObject({
      refresh: null,
      handoff: { verifier: newer, returnTarget: 'archive' },
    });
  });

  it('self-aborts a late signup completion without overwriting a newer handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    let resolve!: (tokens: NativeSessionTokens) => void;
    subject.api.completeSignup.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolve = accept)),
    );

    const completion = subject.runtime.completeSignup(true);
    await vi.waitFor(() => expect(subject.api.completeSignup).toHaveBeenCalledTimes(1));
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await subject.vault.saveLoginHandoff(newer, 'map', '2026-08-15T07:31:00Z');
    resolve(SECOND_TOKENS);
    await completion;

    expect(subject.api.logout).toHaveBeenCalledWith(SECOND_TOKENS.accessToken, 'current');
    expect(subject.api.confirm).not.toHaveBeenCalled();
    expect(subject.vault.snapshot()).toMatchObject({
      refresh: null,
      handoff: { verifier: newer, returnTarget: 'map', signup: null },
    });
  });

  it('rejects a late refresh successor after the durable request pair changes', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    subject.api.me.mockClear();
    let resolve!: (tokens: NativeSessionTokens) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolve = accept)),
    );

    const refreshing = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await subject.vault.saveLoginHandoff(newer, 'me', '2026-08-15T07:31:00Z');
    await subject.vault.saveIssuedSession(SECOND_TOKENS, {
      verifier: newer,
      signupTicket: null,
    });
    resolve(THIRD_TOKENS);
    await refreshing;

    expect(subject.api.logout).toHaveBeenCalledWith(THIRD_TOKENS.accessToken, 'current');
    expect(subject.api.me).not.toHaveBeenCalled();
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
  });

  it('keeps a late refresh successor revoke retry exact after a newer session wins', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    subject.api.me.mockClear();
    let resolve!: (tokens: NativeSessionTokens) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolve = accept)),
    );

    const refreshing = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await subject.vault.saveLoginHandoff(newer, 'me', '2026-08-15T07:31:00Z');
    await subject.vault.saveIssuedSession(SECOND_TOKENS, {
      verifier: newer,
      signupTicket: null,
    });
    subject.api.logout.mockRejectedValueOnce(new Error('offline'));
    resolve(THIRD_TOKENS);
    await refreshing;

    expect(subject.runtime.getResidualSnapshot()).toEqual({
      phase: 'residual-session-warning',
      canRetryCleanup: true,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });

    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.retry();

    expect(subject.api.logout).toHaveBeenCalledTimes(2);
    expect(subject.api.logout).toHaveBeenNthCalledWith(2, THIRD_TOKENS.accessToken, 'current');
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(subject.runtime.getResidualSnapshot()).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
  });

  it('clears only the selected invalid refresh and preserves an independent handoff', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('archive');
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_REFRESH_INVALID'));

    await subject.runtime.refresh();

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.vault.snapshot()).toMatchObject({
      refresh: null,
      handoff: { returnTarget: 'archive', signup: null },
    });
  });

  it.each(
    [
      'AUTH_REFRESH_EXPIRED',
      'AUTH_SESSION_REVOKED',
      'AUTH_REFRESH_REUSED',
      'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
      'AUTH_ACCOUNT_DISABLED',
    ].flatMap((code) => [[code, 'login'] as const, [code, 'signup'] as const]),
  )('clears the exact Native session and %s %s handoff on terminal refresh', async (code, kind) => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin(kind === 'signup' ? 'me' : 'archive');
    if (kind === 'signup') await subject.runtime.handleLink(signupLink());
    subject.api.refresh.mockRejectedValueOnce(problem(code as AuthProblemCode));

    await subject.runtime.refresh();

    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(
      NATIVE_AUTH_INSTALL_MARKER_VALUE,
    );
    expect(subject.runtime.getSnapshot()).toEqual(
      code === 'AUTH_ACCOUNT_DISABLED'
        ? { phase: 'terminal-error', reason: 'account-unavailable' }
        : { phase: 'anonymous', notice: 'none' },
    );
  });

  it('preserves a newer handoff while a terminal refresh clears its operation-owned session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    let rejectRefresh!: (error: unknown) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectRefresh = reject)),
    );

    const refresh = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(10));
    await subject.runtime.startLogin('archive');
    const newerHandoff = subject.vault.snapshot().handoff;
    rejectRefresh(problem('AUTH_REFRESH_REUSED'));
    await refresh;

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.vault.snapshot()).toEqual({
      schemaVersion: '1',
      refresh: null,
      handoff: newerHandoff,
    });
  });

  it('recovers an observed proxy failure on explicit retry using the same refresh request ID', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockRejectedValueOnce(new NativeAuthApiFailure('transport', null, null, 'observed-response'));
    await subject.runtime.refresh();
    expect(subject.runtime.getSnapshot()).toMatchObject({phase: 'retryable-error', reason: 'refresh'});
    const original = subject.api.refresh.mock.calls.at(-1);
    expect(original).toBeDefined();
    await Promise.all([subject.runtime.retry(), subject.runtime.retry()]);
    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.api.refresh.mock.calls.at(-1)).toEqual(original);
    expect(subject.runtime.getSnapshot()).toMatchObject({phase: 'authenticated'});
  });

  it('preserves refresh, pending request and handoff for malformed refresh input', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('archive');
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_REQUEST_INVALID'));

    await subject.runtime.refresh();

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'terminal-error', reason: 'contract' });
    expect(subject.vault.snapshot()).toMatchObject({
      refresh: {
        refreshToken: TOKENS.refreshToken,
        pendingRequestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
      },
      handoff: { returnTarget: 'archive', signup: null },
    });
  });

  it('preserves an ambient refresh when an issued-session write fails', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('me');
    subject.failSecureWrite = true;
    subject.api.logout.mockImplementationOnce(async () => {
      subject.failSecureWrite = false;
    });

    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));

    expect(subject.vault.snapshot()).toEqual({
      schemaVersion: '1',
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: null,
    });
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'storage-unavailable',
      canRetry: false,
      canClearLocal: true,
    });
  });

  it('projects deletion-pending from refresh and retains generic endpoint credentials', async () => {
    const subject = await fixture();
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'me',
      '2026-08-15T07:30:00Z',
    );
    await subject.vault.saveIssuedSession(TOKENS, {
      verifier: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      signupTicket: null,
    });
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));

    await subject.runtime.boot();

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot().refresh).not.toBeNull();
  });

  it('projects deletion-pending from authenticated account load', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));

    await subject.runtime.handleLink(membershipLink());

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot().refresh).not.toBeNull();
  });

  it('keeps deletion-pending when selected ticket cleanup falls back to ambient refresh', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('me');
    subject.api.exchangeTicket.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));

    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot()).toMatchObject({ refresh: expect.any(Object), handoff: null });
  });

  it('projects deletion-pending while probing an unknown withdrawal result', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));

    await subject.runtime.retry();

    expect(subject.api.withdraw).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(
      NATIVE_AUTH_INSTALL_MARKER_VALUE,
    );
  });

  it('cleans the exact withdrawal session when an expired-access refresh returns tombstone', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('archive');
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));

    await subject.runtime.retry();

    expect(subject.api.withdraw).toHaveBeenCalledTimes(1);
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(
      NATIVE_AUTH_INSTALL_MARKER_VALUE,
    );
  });

  it('cleans the exact refresh successor when its withdrawal probe returns tombstone', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    await subject.runtime.startLogin('archive');
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    subject.api.me
      .mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'))
      .mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);

    await subject.runtime.retry();

    expect(subject.api.withdraw).toHaveBeenCalledTimes(1);
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'deletion-pending' });
    expect(subject.vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(subject.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(
      NATIVE_AUTH_INSTALL_MARKER_VALUE,
    );
  });

  it('does not let a withdrawal refresh tombstone clear a newer session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
    let rejectRefresh!: (error: unknown) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_resolve, reject) => (rejectRefresh = reject)),
    );

    const probe = subject.runtime.retry();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    vi.mocked(subject.crypto.randomBytes).mockResolvedValue(new Uint8Array(32).fill(11));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    rejectRefresh(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    await probe;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
  });

  it('keeps withdrawal tombstone cleanup recoverable when SecureStore is locked', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    subject.failSecureRemove = true;

    await subject.runtime.retry();

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'storage-unavailable',
      canRetry: false,
      canClearLocal: true,
    });
    expect(subject.vault.snapshot().refresh).not.toBeNull();
  });

  it('ignores a late account success and return navigation after logout', async () => {
    const subject = await fixture();
    await openLogin(subject);
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    let resolveMe!: (account: typeof ACCOUNT) => void;
    subject.api.me.mockImplementationOnce(
      () => new Promise<typeof ACCOUNT>((accept) => (resolveMe = accept)),
    );

    const login = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.me).toHaveBeenCalledTimes(1));
    await subject.runtime.logout('current');
    resolveMe(ACCOUNT);
    await login;

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
    expect(subject.vault.snapshot().refresh).toBeNull();
    expect(onReturn).not.toHaveBeenCalled();
  });

  it('does not continue a stale session confirmation after logout', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let resolveConfirm!: () => void;
    subject.api.confirm.mockImplementationOnce(
      () => new Promise<void>((accept) => (resolveConfirm = accept)),
    );

    const login = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.confirm).toHaveBeenCalledTimes(1));
    await subject.runtime.logout('current');
    resolveConfirm();
    await login;

    expect(subject.api.me).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
  });

  it('does not let a stale account failure clear a newer session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    let rejectMe!: (error: unknown) => void;
    subject.api.me.mockImplementationOnce(
      () => new Promise<typeof ACCOUNT>((_accept, reject) => (rejectMe = reject)),
    );

    const login = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.me).toHaveBeenCalledTimes(1));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.refresh();
    rejectMe(problem('AUTH_SESSION_REVOKED'));
    await login;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
  });

  it('does not let a stale policy bootstrap overwrite a newer session projection', async () => {
    const subject = await fixture();
    await openLogin(subject);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    let resolveBootstrap!: (bootstrap: typeof BOOTSTRAP) => void;
    subject.api.bootstrap.mockImplementationOnce(
      () => new Promise<typeof BOOTSTRAP>((accept) => (resolveBootstrap = accept)),
    );

    const login = subject.runtime.handleLink(membershipLink());
    await vi.waitFor(() => expect(subject.api.bootstrap).toHaveBeenCalledTimes(2));
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.refresh();
    resolveBootstrap(BOOTSTRAP);
    await login;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
  });

  it('does not let a stale policy acceptance completion reload over a newer session', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    await subject.runtime.startLogin('archive');
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink(MEMBERSHIP_TICKET, 'archive'));
    let resolveAcceptance!: () => void;
    subject.api.acceptPolicy.mockImplementationOnce(
      () => new Promise<void>((accept) => (resolveAcceptance = accept)),
    );

    const acceptance = subject.runtime.acceptCurrentPolicy(true);
    await vi.waitFor(() => expect(subject.api.acceptPolicy).toHaveBeenCalledTimes(1));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    resolveAcceptance();
    await acceptance;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
    expect(onReturn).toHaveBeenCalledOnce();
    expect(onReturn).toHaveBeenCalledWith({ target: 'me', presentationGeneration: null });
  });

  it('discards an authenticated policy return binding when logout wins', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    await subject.runtime.startLogin('archive');
    const onReturn = vi.fn();
    subject.runtime.setReturnHandler(onReturn);
    subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await subject.runtime.handleLink(membershipLink(MEMBERSHIP_TICKET, 'archive'));
    expect(subject.runtime.getSnapshot().phase).toBe('policy-required');

    await subject.runtime.logout('current');

    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
    expect(subject.vault.snapshot().refresh).toBeNull();
    expect(onReturn).not.toHaveBeenCalled();
  });

  it('converges simultaneous logout intents to the stronger all-session scope', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();

    const current = subject.runtime.logout('current');
    const all = subject.runtime.logout('all');
    await expect(Promise.all([current, all])).resolves.toEqual([
      { outcome: 'completed', scope: 'all' },
      { outcome: 'completed', scope: 'all' },
    ]);

    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'all');
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
  });

  it('does not claim a late all-session logout after the current scope is frozen', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let resolve!: () => void;
    subject.api.logout.mockImplementationOnce(
      () => new Promise<void>((accept) => (resolve = accept)),
    );

    const current = subject.runtime.logout('current');
    await vi.waitFor(() => expect(subject.api.logout).toHaveBeenCalledTimes(1));

    await expect(subject.runtime.logout('all')).resolves.toEqual({
      outcome: 'not-accepted',
      reason: 'scope-frozen',
      requestedScope: 'all',
      frozenScope: 'current',
    });
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'logging-out', scope: 'current' });
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'current');

    resolve();
    await expect(current).resolves.toEqual({ outcome: 'completed', scope: 'current' });
    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
  });

  it('never downgrades an all-session logout when a weaker intent joins', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();

    const all = subject.runtime.logout('all');
    const current = subject.runtime.logout('current');

    await expect(Promise.all([all, current])).resolves.toEqual([
      { outcome: 'completed', scope: 'all' },
      { outcome: 'completed', scope: 'all' },
    ]);
    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'all');
  });

  it('does not let a late logout success clear a newly installed session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let resolveLogout!: () => void;
    subject.api.logout.mockImplementationOnce(
      () => new Promise<void>((accept) => (resolveLogout = accept)),
    );

    const logout = subject.runtime.logout('current');
    await vi.waitFor(() => expect(subject.api.logout).toHaveBeenCalledTimes(1));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    resolveLogout();
    await logout;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
  });

  it('does not let a late logout failure clear or replace a newly installed session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let rejectLogout!: (error: unknown) => void;
    subject.api.logout.mockImplementationOnce(
      () => new Promise<void>((_accept, reject) => (rejectLogout = reject)),
    );

    const logout = subject.runtime.logout('current');
    await vi.waitFor(() => expect(subject.api.logout).toHaveBeenCalledTimes(1));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    rejectLogout(problem('AUTH_SESSION_REVOKED'));
    await expect(logout).resolves.toEqual({ outcome: 'failed', scope: 'current' });

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
  });

  it('waits for an in-flight refresh and logs out its exact successor session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let resolveRefresh!: (tokens: NativeSessionTokens) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((accept) => (resolveRefresh = accept)),
    );

    const refresh = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    const logout = subject.runtime.logout('current');
    expect(subject.api.logout).not.toHaveBeenCalled();
    resolveRefresh(SECOND_TOKENS);
    await refresh;
    await logout;

    expect(subject.api.logout).toHaveBeenCalledTimes(1);
    expect(subject.api.logout).toHaveBeenCalledWith(SECOND_TOKENS.accessToken, 'current');
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });

  it('treats an in-flight terminal refresh as an already completed logout', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.logout.mockClear();
    let rejectRefresh!: (error: unknown) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((_accept, reject) => (rejectRefresh = reject)),
    );

    const refresh = subject.runtime.refresh();
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
    const logout = subject.runtime.logout('current');
    rejectRefresh(problem('AUTH_SESSION_REVOKED'));
    await refresh;

    await expect(logout).resolves.toEqual({ outcome: 'completed', scope: 'current' });
    expect(subject.api.logout).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'signed-out' });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });

  it('does not let a stale withdrawal probe publish over a newly installed session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const confirmation = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(confirmation!);
    let resolveProbe!: (account: typeof ACCOUNT) => void;
    subject.api.me.mockImplementationOnce(
      () => new Promise<typeof ACCOUNT>((accept) => (resolveProbe = accept)),
    );

    const probe = subject.runtime.retry();
    await vi.waitFor(() => expect(subject.api.me).toHaveBeenCalledTimes(3));
    subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    resolveProbe({ ...ACCOUNT, policyAcceptanceRequired: true });
    await probe;

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
  });

  it.each([
    ['deletion pending', problem('AUTH_ACCOUNT_DELETION_PENDING')],
    ['rate limit', problem('AUTH_RATE_LIMITED')],
    ['terminal reuse', problem('AUTH_REFRESH_REUSED')],
  ])(
    'does not publish a stale refresh %s failure over a newer session',
    async (_label, failure) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      let rejectRefresh!: (error: unknown) => void;
      subject.api.refresh.mockImplementationOnce(
        () => new Promise<NativeSessionTokens>((_accept, reject) => (rejectRefresh = reject)),
      );

      const refresh = subject.runtime.refresh();
      await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(1));
      subject.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
      await subject.runtime.startLogin('me');
      await subject.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
      rejectRefresh(failure);
      await refresh;

      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'authenticated',
        policyAcceptanceRequired: false,
      });
      expect(subject.vault.snapshot().refresh).toEqual({
        refreshToken: SECOND_TOKENS.refreshToken,
        pendingRequestId: null,
      });
    },
  );

  it('retries the captured trusted policy URL after the state changes', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(signupLink());
    vi.mocked(subject.browser.openPolicy)
      .mockRejectedValueOnce(new Error('backgrounded'))
      .mockResolvedValueOnce(undefined);

    await subject.runtime.openPolicy('terms');
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'browser',
      canRetry: true,
    });
    await subject.runtime.retry();
    expect(subject.browser.openPolicy).toHaveBeenCalledTimes(2);
    expect(subject.browser.openPolicy).toHaveBeenNthCalledWith(
      2,
      'https://pinpop.example/legal/terms/2026-08-01',
    );
    expect(subject.runtime.getSnapshot().phase).toBe('signup-policy-required');
  });

  it('invalidates a destructive confirmation on background and never replays DELETE', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const stale = await subject.runtime.prepareWithdrawal();
    expect(stale).not.toBeNull();
    subject.runtime.invalidatePrincipalBindings();
    await subject.runtime.confirmWithdrawal(stale!);
    expect(subject.api.withdraw).not.toHaveBeenCalled();

    await subject.runtime.onForeground();
    const fresh = await subject.runtime.prepareWithdrawal();
    subject.api.withdraw.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'outcome-unknown'),
    );
    await subject.runtime.confirmWithdrawal(fresh!);
    expect(subject.api.withdraw).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'withdrawal-result-unknown',
    });
    await subject.runtime.retry();
    expect(subject.api.withdraw).toHaveBeenCalledTimes(1);
    expect(subject.api.me).toHaveBeenCalled();
  });

  it('cancels the current withdrawal confirmation without external or principal mutation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const confirmation = await subject.runtime.prepareWithdrawal();
    expect(confirmation).not.toBeNull();
    const vaultBefore = subject.vault.snapshot();
    const principalEpochBefore = subject.runtime.getSavedPlacePrincipalEpoch();
    const apiCallsBefore = Object.fromEntries(
      Object.entries(subject.api).map(([name, operation]) => [name, operation.mock.calls.length]),
    );
    const eventsBefore = [...subject.events];

    expect(subject.runtime.cancelWithdrawalConfirmation()).toBe(true);

    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(principalEpochBefore);
    expect(subject.vault.snapshot()).toEqual(vaultBefore);
    expect(subject.events).toEqual(eventsBefore);
    expect(
      Object.fromEntries(
        Object.entries(subject.api).map(([name, operation]) => [name, operation.mock.calls.length]),
      ),
    ).toEqual(apiCallsBefore);

    await subject.runtime.confirmWithdrawal(confirmation!);
    expect(subject.api.withdraw).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });

    const freshConfirmation = await subject.runtime.prepareWithdrawal();
    expect(freshConfirmation).not.toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'withdrawal-confirmation' });

    await subject.runtime.confirmWithdrawal(confirmation!);
    expect(subject.api.withdraw).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'withdrawal-confirmation' });

    await subject.runtime.confirmWithdrawal(freshConfirmation!);
    expect(subject.api.withdraw).toHaveBeenCalledOnce();
  });

  it('cancels after component-local confirmation loss and background invalidation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    expect(await subject.runtime.prepareWithdrawal()).not.toBeNull();
    subject.runtime.invalidatePrincipalBindings();
    const principalEpochBeforeCancel = subject.runtime.getSavedPlacePrincipalEpoch();
    const vaultBeforeCancel = subject.vault.snapshot();

    expect(subject.runtime.cancelWithdrawalConfirmation()).toBe(true);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(principalEpochBeforeCancel);
    expect(subject.vault.snapshot()).toEqual(vaultBeforeCancel);
    expect(subject.api.withdraw).not.toHaveBeenCalled();
  });

  it('makes cancellation a no-op outside confirmation and while withdrawal is dispatching', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const authenticated = subject.runtime.getSnapshot();
    expect(subject.runtime.cancelWithdrawalConfirmation()).toBe(false);
    expect(subject.runtime.getSnapshot()).toBe(authenticated);

    const confirmation = await subject.runtime.prepareWithdrawal();
    let resolveWithdrawal!: (status: 204) => void;
    subject.api.withdraw.mockImplementationOnce(
      () => new Promise<204>((resolve) => (resolveWithdrawal = resolve)),
    );
    const withdrawal = subject.runtime.confirmWithdrawal(confirmation!);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'withdrawing' });
    expect(subject.runtime.cancelWithdrawalConfirmation()).toBe(false);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'withdrawing' });
    resolveWithdrawal(204);
    await withdrawal;
  });

  it('owns one save refresh and resends the exact same frozen request with the successor Bearer', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    const signal = new AbortController().signal;
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
        retryAfterSeconds: null,
      })
      .mockResolvedValueOnce({ kind: 'success', body: { ok: true } });

    await expect(subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, signal)).resolves.toEqual({
      kind: 'success',
      body: { ok: true },
    });

    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledTimes(2);
    expect(subject.savedPlaceRequester.request).toHaveBeenNthCalledWith(
      1,
      TOKENS.accessToken,
      SAVED_PLACE_REQUEST,
      signal,
    );
    expect(subject.savedPlaceRequester.request).toHaveBeenNthCalledWith(
      2,
      SECOND_TOKENS.accessToken,
      SAVED_PLACE_REQUEST,
      signal,
    );
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch);
  });

  it('keeps detail Bearer ownership inside runtime and returns only the bounded token-free result', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const signal = new AbortController().signal;
    subject.savedPlaceDetailRequester.request.mockResolvedValueOnce({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'HTTP', status: 404, retryable: false },
      },
    });

    const result = await subject.runtime.requestSavedPlaceCardDetail(
      DETAIL_PATH,
      DETAIL_CARD_ID,
      signal,
      DETAIL_OWNER,
    );
    expect(result).toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'HTTP', status: 404, retryable: false },
      },
    });
    expect(subject.savedPlaceDetailRequester.request).toHaveBeenCalledWith(
      TOKENS.accessToken,
      DETAIL_PATH,
      DETAIL_CARD_ID,
      signal,
    );
    expect(JSON.stringify(result)).not.toContain(TOKENS.accessToken);
  });

  it('advances the saved-place principal epoch synchronously when logout begins', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    let releaseLogout!: () => void;
    subject.api.logout.mockImplementationOnce(
      () => new Promise<void>((resolve) => (releaseLogout = resolve)),
    );

    const logout = subject.runtime.logout('current');
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch + 1);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'logging-out', scope: 'current' });
    await vi.waitFor(() => expect(subject.api.logout).toHaveBeenCalledOnce());
    releaseLogout();
    await logout;
  });

  it('fences a detail result or rejection after background invalidates its private binding', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    let resolve!: (value: {
      kind: 'detail';
      result: {
        kind: 'DETAIL_REQUEST_FAILURE';
        failure: { kind: 'TRANSPORT'; retryable: true };
      };
    }) => void;
    subject.savedPlaceDetailRequester.request.mockImplementationOnce(
      () => new Promise((accept) => (resolve = accept)),
    );
    const pending = subject.runtime.requestSavedPlaceCardDetail(
      DETAIL_PATH,
      DETAIL_CARD_ID,
      new AbortController().signal,
      DETAIL_OWNER,
    );
    await vi.waitFor(() =>
      expect(subject.savedPlaceDetailRequester.request).toHaveBeenCalledOnce(),
    );
    const lease = subject.runtime.invalidatePrincipalBindings();
    resolve({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'TRANSPORT', retryable: true },
      },
    });
    await expect(pending).resolves.toEqual({ kind: 'stale' });

    await expect(subject.runtime.onForeground(lease)).resolves.toMatchObject({ outcome: 'SAME' });
    let reject!: (error: Error) => void;
    subject.savedPlaceDetailRequester.request.mockImplementationOnce(
      () => new Promise((_resolve, rejectPromise) => (reject = rejectPromise)),
    );
    const rejected = subject.runtime.requestSavedPlaceCardDetail(
      DETAIL_PATH,
      DETAIL_CARD_ID,
      new AbortController().signal,
      DETAIL_OWNER,
    );
    await vi.waitFor(() =>
      expect(subject.savedPlaceDetailRequester.request).toHaveBeenCalledTimes(2),
    );
    subject.runtime.invalidatePrincipalBindings();
    reject(new Error('late network'));
    await expect(rejected).resolves.toEqual({ kind: 'stale' });
    expect(Object.keys(lease)).toEqual([]);
  });

  it('preserves only a current response cleanup Auth outcome and its post-cleanup epoch', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    subject.savedPlaceDetailRequester.request.mockResolvedValueOnce({
      kind: 'auth-problem',
      problem: problem('AUTH_REFRESH_AMBIGUOUS_EXPIRED').problem,
      retryAfterSeconds: null,
    });

    await expect(
      subject.runtime.requestSavedPlaceCardDetail(
        DETAIL_PATH,
        DETAIL_CARD_ID,
        new AbortController().signal,
        DETAIL_OWNER,
      ),
    ).resolves.toEqual({
      kind: 'auth',
      code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
      retryNotBeforeEpochMs: null,
      principalEpochAfterCleanup: epoch + 1,
    });
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch + 1);
    expect(subject.runtime.getSavedPlaceDetailAuthCleanupMarker()).toMatchObject({
      owner: DETAIL_OWNER,
      previousPrincipalEpoch: epoch,
      principalEpoch: epoch + 1,
    });
    expect(Object.keys(DETAIL_OWNER)).toEqual([]);
  });

  it.each(['AUTH_REFRESH_INVALID', 'AUTH_SESSION_REVOKED'] as const)(
    'invalidates saved-place ownership before publishing a %s cleanup storage failure',
    async (code) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
      subject.failSecureRemove = true;
      subject.savedPlaceDetailRequester.request.mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem(code).problem,
        retryAfterSeconds: null,
      });

      await expect(
        subject.runtime.requestSavedPlaceCardDetail(
          DETAIL_PATH,
          DETAIL_CARD_ID,
          new AbortController().signal,
          DETAIL_OWNER,
        ),
      ).resolves.toEqual({ kind: 'stale' });
      expect(subject.runtime.getSnapshot()).toMatchObject({ phase: 'storage-unavailable' });
      expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch + 1);
      expect(subject.runtime.getSavedPlaceDetailAuthCleanupMarker()).toBeNull();
    },
  );

  it('cannot clear or publish over a newer durable refresh successor', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    let resolveDetail!: (value: {
      kind: 'auth-problem';
      problem: ReturnType<typeof problem>['problem'];
      retryAfterSeconds: null;
    }) => void;
    subject.savedPlaceDetailRequester.request.mockImplementationOnce(
      () => new Promise((resolve) => (resolveDetail = resolve)),
    );
    const pending = subject.runtime.requestSavedPlaceCardDetail(
      DETAIL_PATH,
      DETAIL_CARD_ID,
      new AbortController().signal,
      DETAIL_OWNER,
    );
    await vi.waitFor(() =>
      expect(subject.savedPlaceDetailRequester.request).toHaveBeenCalledOnce(),
    );
    const selectedRefresh = subject.vault.snapshot().refresh;
    expect(selectedRefresh).not.toBeNull();
    await subject.vault.saveRefreshSuccessor(SECOND_TOKENS, selectedRefresh!);

    resolveDetail({
      kind: 'auth-problem',
      problem: problem('AUTH_REFRESH_INVALID').problem,
      retryAfterSeconds: null,
    });

    await expect(pending).resolves.toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'TRANSPORT', retryable: true },
      },
    });
    expect(subject.vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch);
    expect(subject.runtime.getSavedPlaceDetailAuthCleanupMarker()).toBeNull();
  });

  it.each(['AUTH_REFRESH_AMBIGUOUS_EXPIRED', 'AUTH_REFRESH_INVALID'] as const)(
    'finishes logout when concurrent detail cleanup for %s wins the exact vault CAS',
    async (code) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      let releaseCleanup!: () => void;
      const cleanupGate = new Promise<void>((resolve) => {
        releaseCleanup = resolve;
      });
      const selectedSession = subject.vault.clearSelectedSession.bind(subject.vault);
      const selectedRefresh = subject.vault.clearSelectedRefresh.bind(subject.vault);
      const cleanupSpy =
        code === 'AUTH_REFRESH_INVALID'
          ? vi
              .spyOn(subject.vault, 'clearSelectedRefresh')
              .mockImplementationOnce(async (selection) => {
                const result = await selectedRefresh(selection);
                await cleanupGate;
                return result;
              })
          : vi
              .spyOn(subject.vault, 'clearSelectedSession')
              .mockImplementationOnce(async (selection) => {
                const result = await selectedSession(selection);
                await cleanupGate;
                return result;
              });
      subject.savedPlaceDetailRequester.request.mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem(code).problem,
        retryAfterSeconds: null,
      });
      const detail = subject.runtime.requestSavedPlaceCardDetail(
        DETAIL_PATH,
        DETAIL_CARD_ID,
        new AbortController().signal,
        DETAIL_OWNER,
      );
      await vi.waitFor(() => expect(cleanupSpy).toHaveBeenCalledOnce());
      await vi.waitFor(() => expect(subject.vault.snapshot().refresh).toBeNull());

      await expect(subject.runtime.logout('current')).resolves.toEqual({
        outcome: 'completed',
        scope: 'current',
      });
      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'anonymous',
        notice: 'signed-out',
      });
      expect(subject.vault.snapshot().refresh).toBeNull();

      releaseCleanup();
      await expect(detail).resolves.toEqual({ kind: 'stale' });
      expect(subject.runtime.getSavedPlaceDetailAuthCleanupMarker()).toBeNull();
      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'anonymous',
        notice: 'signed-out',
      });
    },
  );

  it('propagates caller cancellation without converting it into a detail failure', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.savedPlaceDetailRequester.request.mockRejectedValueOnce(
      new NativeSavedPlaceCardDetailRequestAborted(),
    );
    await expect(
      subject.runtime.requestSavedPlaceCardDetail(
        DETAIL_PATH,
        DETAIL_CARD_ID,
        new AbortController().signal,
        DETAIL_OWNER,
      ),
    ).rejects.toBeInstanceOf(NativeSavedPlaceCardDetailRequestAborted);
  });

  it('returns a single-use foreground SAME only for a usable unchanged logical session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const notificationPrincipal = subject.runtime.getNotificationPrincipalEpoch();
    const lease = subject.runtime.invalidatePrincipalBindings();
    expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(notificationPrincipal);
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);

    await expect(subject.runtime.onForeground(lease)).resolves.toEqual({
      generation: 1,
      outcome: 'SAME',
      principalEpoch: subject.runtime.getSavedPlacePrincipalEpoch(),
    });
    await expect(subject.runtime.onForeground(lease)).resolves.toBeNull();
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(notificationPrincipal);
  });

  it('accepts only the latest foreground lease across rapid background cycles', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    let resolveRefresh!: (tokens: NativeSessionTokens) => void;
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((resolve) => (resolveRefresh = resolve)),
    );

    const firstLease = subject.runtime.invalidatePrincipalBindings();
    const firstForeground = subject.runtime.onForeground(firstLease);
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledOnce());
    const secondLease = subject.runtime.invalidatePrincipalBindings();
    const secondForeground = subject.runtime.onForeground(secondLease);
    resolveRefresh(SECOND_TOKENS);

    await expect(firstForeground).resolves.toBeNull();
    await expect(secondForeground).resolves.toEqual({
      generation: 1,
      outcome: 'SAME',
      principalEpoch: subject.runtime.getSavedPlacePrincipalEpoch(),
    });

    let resolveLateRefresh!: (tokens: NativeSessionTokens) => void;
    subject.nowMs = Date.parse('2026-08-15T08:02:00Z');
    subject.api.refresh.mockImplementationOnce(
      () => new Promise<NativeSessionTokens>((resolve) => (resolveLateRefresh = resolve)),
    );
    const staleLease = subject.runtime.invalidatePrincipalBindings();
    const staleForeground = subject.runtime.onForeground(staleLease);
    await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(2));
    subject.runtime.invalidatePrincipalBindings();
    resolveLateRefresh(THIRD_TOKENS);
    await expect(staleForeground).resolves.toBeNull();
    await expect(
      subject.runtime.requestSavedPlaceCardDetail(
        DETAIL_PATH,
        DETAIL_CARD_ID,
        new AbortController().signal,
        DETAIL_OWNER,
      ),
    ).resolves.toEqual({ kind: 'stale' });
  });

  it('invalidates saved-place views for policy refresh outcomes but preserves retryable recovery', async () => {
    const policy = await fixture();
    await openLogin(policy);
    await policy.runtime.handleLink(membershipLink());
    const policyEpoch = policy.runtime.getSavedPlacePrincipalEpoch();
    policy.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    policy.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });

    await expect(policy.runtime.refresh()).resolves.toBe(true);
    expect(policy.runtime.getSnapshot()).toMatchObject({ phase: 'policy-required' });
    expect(policy.runtime.getSavedPlacePrincipalEpoch()).toBe(policyEpoch + 1);

    const retryable = await fixture();
    await openLogin(retryable);
    await retryable.runtime.handleLink(membershipLink());
    const retryableEpoch = retryable.runtime.getSavedPlacePrincipalEpoch();
    retryable.api.refresh.mockRejectedValueOnce(new Error('offline'));

    await expect(retryable.runtime.refreshSavedPlaceSession(retryableEpoch)).resolves.toBe(
      'failed',
    );
    expect(retryable.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'refresh',
    });
    expect(retryable.runtime.getSavedPlacePrincipalEpoch()).toBe(retryableEpoch);
  });

  it('distinguishes changed and unavailable foreground principals without readable lease fields', async () => {
    const changed = await fixture();
    await openLogin(changed);
    await changed.runtime.handleLink(membershipLink());
    const notificationPrincipal = changed.runtime.getNotificationPrincipalEpoch();
    const changedLease = changed.runtime.invalidatePrincipalBindings();
    await changed.runtime.logout('current');
    expect(changed.runtime.getNotificationPrincipalEpoch()).not.toBe(notificationPrincipal);
    changed.api.exchangeTicket.mockResolvedValueOnce(SECOND_TOKENS);
    await changed.runtime.startLogin('me');
    await changed.runtime.handleLink(membershipLink(`pp_nt_v1.${SECOND_OPAQUE}`));
    expect(changed.runtime.getSnapshot()).toEqual({
      phase: 'authenticated',
      policyAcceptanceRequired: false,
    });
    expect(changed.runtime.getNotificationPrincipalEpoch()).not.toBe(notificationPrincipal);
    await expect(changed.runtime.onForeground(changedLease)).resolves.toEqual({
      generation: 1,
      outcome: 'CHANGED',
    });

    const unavailable = await fixture();
    await openLogin(unavailable);
    unavailable.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
    await unavailable.runtime.handleLink(membershipLink());
    const unavailableLease = unavailable.runtime.invalidatePrincipalBindings();
    await expect(unavailable.runtime.onForeground(unavailableLease)).resolves.toEqual({
      generation: 1,
      outcome: 'UNAVAILABLE',
    });
    expect(Object.keys(unavailableLease)).toEqual([]);
  });

  it('stops after the refreshed save response and preserves the exact Native Auth action', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
        retryAfterSeconds: null,
      })
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_FORBIDDEN').problem,
        retryAfterSeconds: null,
      });

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_FORBIDDEN',
          channel: 'native',
          cleanup: 'none',
          next: 'none',
        },
      },
    });
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledTimes(2);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
  });

  it('never refreshes twice when an expired local access successor is also rejected', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceRequester.request.mockResolvedValueOnce({
      kind: 'auth-problem',
      problem: problem('AUTH_ACCESS_EXPIRED').problem,
      retryAfterSeconds: null,
    });

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_ACCESS_EXPIRED',
          channel: 'native',
          cleanup: 'none',
          next: 'refresh-once',
        },
      },
    });

    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledOnce();
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledWith(
      SECOND_TOKENS.accessToken,
      SAVED_PLACE_REQUEST,
      expect.any(AbortSignal),
    );
  });

  it('preserves refresh backoff and consumes it only on an explicit same-request retry', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.savedPlaceRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
        retryAfterSeconds: null,
      })
      .mockResolvedValueOnce({ kind: 'success', body: { ok: true } });
    subject.api.refresh
      .mockRejectedValueOnce(problem('AUTH_RATE_LIMITED'))
      .mockResolvedValueOnce(SECOND_TOKENS);

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_RATE_LIMITED',
          channel: 'native',
          cleanup: 'none',
          next: 'retry-after-backoff',
        },
        retryNotBeforeEpochMs: NOW + 60_000,
      },
    });
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);

    subject.nowMs += 59_999;
    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: { code: 'AUTH_RATE_LIMITED', next: 'retry-after-backoff' },
      },
    });
    expect(subject.api.refresh).toHaveBeenCalledTimes(1);
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledTimes(1);

    subject.nowMs += 1;
    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toEqual({ kind: 'success', body: { ok: true } });

    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledTimes(2);
    expect(subject.savedPlaceRequester.request.mock.calls.map((call) => call[1])).toEqual([
      SAVED_PLACE_REQUEST,
      SAVED_PLACE_REQUEST,
    ]);
  });

  it('preserves refresh-in-progress and reloads once before an explicit same-request save', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    subject.savedPlaceRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
        retryAfterSeconds: null,
      })
      .mockResolvedValueOnce({ kind: 'success', body: { ok: true } });
    subject.api.refresh
      .mockRejectedValueOnce(problem('AUTH_REFRESH_IN_PROGRESS'))
      .mockResolvedValueOnce(SECOND_TOKENS);

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_REFRESH_IN_PROGRESS',
          channel: 'native',
          cleanup: 'none',
          next: 'reload-session-once',
        },
      },
    });
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledOnce();

    await expect(subject.runtime.reloadSavedPlaceSession(epoch)).resolves.toBe('completed');
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledOnce();

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toEqual({ kind: 'success', body: { ok: true } });

    expect(subject.api.refresh).toHaveBeenCalledTimes(2);
    expect(subject.savedPlaceRequester.request).toHaveBeenCalledTimes(2);
    expect(subject.savedPlaceRequester.request).toHaveBeenNthCalledWith(
      2,
      SECOND_TOKENS.accessToken,
      SAVED_PLACE_REQUEST,
      expect.any(AbortSignal),
    );
    expect(subject.savedPlaceRequester.request.mock.calls[1]![1]).toBe(
      subject.savedPlaceRequester.request.mock.calls[0]![1],
    );
  });

  it('returns the exact terminal refresh action after proactive refresh cleanup', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_REFRESH_AMBIGUOUS_EXPIRED'));

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      terminalRemediation: 'restart-login',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
          channel: 'native',
          cleanup: 'native-session',
          next: 'restart-login',
        },
      },
    });

    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceRequester.request).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
  });

  it('keeps the exact restart-login action after saved-place cleanup ends the session', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.savedPlaceRequester.request.mockResolvedValueOnce({
      kind: 'auth-problem',
      problem: problem('AUTH_REFRESH_AMBIGUOUS_EXPIRED').problem,
      retryAfterSeconds: null,
    });

    await expect(
      subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal),
    ).resolves.toMatchObject({
      kind: 'failure',
      terminalRemediation: 'restart-login',
      completion: {
        kind: 'auth-action',
        action: {
          code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
          channel: 'native',
          cleanup: 'native-session',
          next: 'restart-login',
        },
      },
    });
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });

  it('cleans a disabled saved-place principal and advances the synchronous save fence', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    subject.savedPlaceRequester.request.mockResolvedValueOnce({
      kind: 'auth-problem',
      problem: problem('AUTH_ACCOUNT_DISABLED').problem,
      retryAfterSeconds: null,
    });

    await subject.runtime.savePlaceCards(SAVED_PLACE_REQUEST, new AbortController().signal);

    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBe(epoch + 1);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'terminal-error',
      reason: 'account-unavailable',
    });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });
});

describe('local AuthSession handoff', () => {
  const callback = 'pinpop-dev://auth/kakao/callback';
  const localLink = () =>
    membershipLink().replace('https://native.pinpop.example/auth/kakao/native', callback);

  it('offers recovery without clearing the verifier, then accepts a delayed callback only once', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValue('returned');
    await openLogin(subject);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'login-recovery', returnTarget: 'me' });
    expect(subject.vault.snapshot().handoff).not.toBeNull();
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
    await subject.runtime.handleLink(localLink());
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.api.confirm).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('explicit recovery cancellation clears the selected verifier and ignores a later callback', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValue('returned');
    await openLogin(subject);
    await subject.runtime.cancelLoginRecovery();
    expect(subject.vault.snapshot().handoff).toBeNull();
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
  });

  it('restart replaces the recovered verifier and remains recoverable', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValue('returned');
    await openLogin(subject);
    const first = subject.vault.snapshot().handoff?.verifier;
    vi.mocked(subject.crypto.randomBytes).mockImplementation(async length => new Uint8Array(length).fill(1));
    await subject.runtime.startLogin('archive');
    expect(subject.vault.snapshot().handoff?.verifier).not.toBe(first);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'login-recovery', returnTarget: 'archive' });
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
  });

  it('expires a recovered handoff before exchanging a delayed callback', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValue('returned');
    await openLogin(subject);
    subject.nowMs += 10 * 60 * 1000;
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
    expect(subject.vault.snapshot().handoff).toBeNull();
  });

  it('routes AuthSession success through the existing exchange and durable write-before-confirm', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValue({
      kind: 'callback',
      url: localLink(),
    });
    await openLogin(subject);
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.api.confirm).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().refresh).not.toBeNull();
  });

  it.each(['success', 'cancelled', 'returned'] as const)(
    'keeps a warm link owner when the browser returns a late %s',
    async (completion) => {
      const subject = await fixture(callback);
      type Result = Awaited<ReturnType<NativeAuthBrowserPort['openAuthorization']>>;
      let complete!: (result: Result) => void;
      vi.mocked(subject.browser.openAuthorization).mockImplementation(
        () =>
          new Promise<Result>((resolve) => {
            complete = resolve;
          }),
      );
      await subject.runtime.boot();
      const opening = subject.runtime.startLogin('me');
      await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
      const link = subject.runtime.handleLink(localLink());
      await link;
      complete(completion === 'success' ? { kind: 'callback', url: localLink() } : completion);
      await opening;
      expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    },
  );

  it.each(['cancelled', 'returned'] as const)('waits for a delivered warm link before browser %s', async completion => {
    const subject = await fixture(callback);
    let cancel!: (result: 'cancelled' | 'returned') => void;
    vi.mocked(subject.browser.openAuthorization).mockImplementation(
      () =>
        new Promise((resolve) => {
          cancel = resolve;
        }),
    );
    await subject.runtime.boot();
    const opening = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
    let finishDigest!: (bytes: Uint8Array) => void;
    vi.mocked(subject.crypto.sha256).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishDigest = resolve;
        }),
    );
    const warm = subject.runtime.handleLink(localLink());
    await vi.waitFor(() => expect(finishDigest).toBeDefined());
    cancel(completion);
    await new Promise<void>((resolve) => setImmediate(resolve));
    expect(subject.vault.snapshot().handoff).not.toBeNull();
    finishDigest(new Uint8Array(32));
    await Promise.all([opening, warm]);
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it.each(['during exchange', 'after exchange'] as const)(
    'preserves a retryable warm callback when cancellation arrives %s',
    async (timing) => {
      const subject = await fixture(callback);
      let cancel!: (result: 'cancelled') => void;
      vi.mocked(subject.browser.openAuthorization).mockImplementationOnce(
        () => new Promise((resolve) => (cancel = resolve)),
      );
      let failExchange!: (error: NativeAuthApiFailure) => void;
      subject.api.exchangeTicket.mockImplementationOnce(
        () => new Promise((_resolve, reject) => (failExchange = reject)),
      );
      await subject.runtime.boot();
      const opening = subject.runtime.startLogin('me');
      await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
      const handoff = subject.vault.snapshot().handoff;
      const warm = subject.runtime.handleLink(localLink());
      await vi.waitFor(() => expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1));
      if (timing === 'during exchange') {
        cancel('cancelled');
        await new Promise<void>((resolve) => setImmediate(resolve));
      }
      failExchange(new NativeAuthApiFailure('transport', null, null, 'observed-response'));
      await warm;
      if (timing === 'after exchange') cancel('cancelled');
      await opening;

      expect(subject.vault.snapshot().handoff).toEqual(handoff);
      expect(subject.runtime.getSnapshot()).toMatchObject({
        phase: 'retryable-error',
        reason: 'membership-ticket',
        canRetry: true,
      });
      await subject.runtime.retry();
      expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(2);
      expect(subject.api.exchangeTicket.mock.calls[1]).toEqual(
        subject.api.exchangeTicket.mock.calls[0],
      );
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    },
  );

  it.each([
    ['no callback', null],
    ['invalid address', localLink().replace('/kakao/callback', '/wrong')],
    ['invalid fragment', `${callback}#invalid`],
    ['different return target', localLink().replace('return=me', 'return=archive')],
  ])('honors browser cancellation with %s', async (_label, link) => {
    const subject = await fixture(callback);
    let cancel!: (result: 'cancelled') => void;
    vi.mocked(subject.browser.openAuthorization).mockImplementationOnce(
      () => new Promise((resolve) => (cancel = resolve)),
    );
    await subject.runtime.boot();
    const opening = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(1));
    if (link !== null) await subject.runtime.handleLink(link);
    cancel('cancelled');
    await opening;

    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'cancelled' });
  });

  it('does not carry callback acceptance into a new login attempt', async () => {
    const subject = await fixture(callback);
    vi.mocked(subject.browser.openAuthorization).mockResolvedValueOnce({
      kind: 'callback',
      url: localLink(),
    });
    subject.api.exchangeTicket.mockRejectedValueOnce(
      new NativeAuthApiFailure('transport', null, null, 'observed-response'),
    );
    await openLogin(subject);
    const firstVerifier = subject.vault.snapshot().handoff?.verifier;
    expect(subject.runtime.getSnapshot().phase).toBe('retryable-error');

    // The fixture deliberately reuses verifier bytes: the login epoch must still isolate attempts.
    let cancel!: (result: 'cancelled') => void;
    vi.mocked(subject.browser.openAuthorization).mockImplementationOnce(
      () => new Promise((resolve) => (cancel = resolve)),
    );
    const next = subject.runtime.startLogin('me');
    await vi.waitFor(() => expect(subject.browser.openAuthorization).toHaveBeenCalledTimes(2));
    expect(subject.vault.snapshot().handoff?.verifier).toBe(firstVerifier);
    cancel('cancelled');
    await next;

    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'cancelled' });
    await subject.runtime.retry();
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
  });

  it('restores the durable verifier for a cold local callback', async () => {
    const subject = await fixture(callback);
    await subject.vault.initialize();
    await subject.vault.saveLoginHandoff(
      'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      'me',
      '2026-08-15T07:30:00Z',
    );
    await subject.runtime.handleLink(localLink());
    expect(subject.api.exchangeTicket).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
});

describe('Native saved map/detail private request Auth boundary', () => {
  const mapRequest = {
    path: '/api/v2/saved-place-map-pins?includeAddress=true',
    method: 'GET',
  } as Parameters<NativeAuthRuntime['requestSavedPlaceMapPreview']>[0];
  const mapSuccess = {
    kind: 'success',
    response: {
      schemaVersion: 'pinpop-saved-place-map-preview.v2',
      items: [],
      page: { limit: 100, nextCursor: null },
    },
  } as const;
  // Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
  const syntheticNonUserWalkingRouteOrigin = {
    longitude: 126.978,
    latitude: 37.5665,
  } as const;
  const syntheticNonUserWalkingRouteSuccess = {
    kind: 'success',
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters: 1_420,
        durationSeconds: 1_020,
        geometry: {
          type: 'LineString',
          coordinates: [
            [126.978, 37.5665],
            [126.984, 37.571],
          ],
        },
        provider: 'KAKAO_MAP',
        attribution: { displayText: '카카오맵 제공' },
      },
    },
  } as const;
  const favoriteSuccess = {
    kind: 'success',
    value: {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: DETAIL_CARD_ID,
      favorite: true,
      revision: 3,
    },
  } as const;
  const key = '20000000-0000-4000-8000-000000000001';
  const rejected = {
    kind: 'auth',
    problem: problem('AUTH_ACCESS_EXPIRED').problem,
    retryNotBeforeEpochMs: null,
  } as const;
  it.each([
    { operation: 'read', recover: true },
    { operation: 'mutate', recover: true },
    { operation: 'read', recover: false },
    { operation: 'mutate', recover: false },
  ] as const)(
    'bounds real UTF-8 Auth recovery on favorite $operation (recovery succeeds: $recover)',
    async ({ operation, recover }) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
      const transport = vi.fn<typeof fetch>(async (_url, init) => {
        const expired =
          !recover ||
          new Headers(init?.headers).get('Authorization') === `Bearer ${TOKENS.accessToken}`;
        const body = JSON.stringify(expired ? rejected.problem : favoriteSuccess.value);
        return new Response(body, {
          status: expired ? 401 : 200,
          headers: {
            'Content-Type': expired ? 'application/problem+json;charset=UTF-8' : 'application/json',
            'Content-Length': String(new TextEncoder().encode(body).byteLength),
            'Cache-Control': expired ? 'no-store' : 'private, no-store, max-age=0',
            ...(expired
              ? {}
              : {
                  Pragma: 'no-cache',
                  'X-Content-Type-Options': 'nosniff',
                  ETag: `"pplc1.${DETAIL_CARD_ID}.3"`,
                }),
          },
        });
      });
      const actual = new AuthenticatedNativeSavedPlaceFavoriteRequester({
        apiOrigin: 'https://api.pinpop.test',
        fetch: transport as typeof fetch,
      });
      subject.savedPlaceFavoriteRequester.read.mockImplementation(actual.read.bind(actual));
      subject.savedPlaceFavoriteRequester.mutate.mockImplementation(actual.mutate.bind(actual));
      const signal = new AbortController().signal;
      const result =
        operation === 'read'
          ? subject.runtime.requestSavedPlaceFavoriteState(DETAIL_CARD_ID, signal)
          : subject.runtime.requestSavedPlaceFavorite(DETAIL_CARD_ID, 2, true, key, signal);
      await expect(result).resolves.toEqual(recover ? favoriteSuccess : rejected);
      expect(subject.api.refresh).toHaveBeenCalledOnce();
      expect(transport).toHaveBeenCalledTimes(2);
      const first = transport.mock.calls[0]!;
      const second = transport.mock.calls[1]!;
      expect(second[0]).toBe(first[0]);
      expect(second[1]).toEqual({
        ...first[1],
        headers: { ...first[1]?.headers, Authorization: `Bearer ${SECOND_TOKENS.accessToken}` },
        signal: expect.any(AbortSignal),
      });
      expect(new Headers(first[1]?.headers).get('Authorization')).toBe(
        `Bearer ${TOKENS.accessToken}`,
      );
      if (operation === 'mutate') {
        expect(second[1]?.body).toBe('{"favorite":true}');
        expect(new Headers(second[1]?.headers).get('Idempotency-Key')).toBe(key);
        expect(new Headers(second[1]?.headers).get('If-Match')).toBe(`"pplc1.${DETAIL_CARD_ID}.2"`);
      }
    },
  );
  it('does not call map/favorite/visit transports without a session or after background invalidation', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    const callAll = () =>
      Promise.all([
        subject.runtime.requestSavedPlaceMapPreview(mapRequest, new AbortController().signal),
        subject.runtime.requestSavedPlaceWalkingRoute(
          DETAIL_CARD_ID,
          syntheticNonUserWalkingRouteOrigin,
          new AbortController().signal,
        ),
        subject.runtime.requestSavedPlaceFavoriteState(
          DETAIL_CARD_ID,
          new AbortController().signal,
        ),
        subject.runtime.requestSavedPlaceFavorite(
          DETAIL_CARD_ID,
          2,
          true,
          key,
          new AbortController().signal,
        ),
        subject.runtime.requestSavedPlaceVisitState(DETAIL_CARD_ID, new AbortController().signal),
      ]);
    await callAll();
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink());
    subject.runtime.invalidatePrincipalBindings();
    await callAll();
    expect(subject.savedPlaceMapRequester.request).not.toHaveBeenCalled();
    expect(subject.savedPlaceWalkingRouteRequester.request).not.toHaveBeenCalled();
    expect(subject.savedPlaceFavoriteRequester.read).not.toHaveBeenCalled();
    expect(subject.savedPlaceFavoriteRequester.mutate).not.toHaveBeenCalled();
    expect(subject.savedPlaceVisitRequester.request).not.toHaveBeenCalled();
  });
  it('recovers map access once using the successor token without changing the request', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceMapRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
      })
      .mockResolvedValueOnce(mapSuccess);
    const signal = new AbortController().signal;
    await expect(subject.runtime.requestSavedPlaceMapPreview(mapRequest, signal)).resolves.toEqual(
      mapSuccess,
    );
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceMapRequester.request.mock.calls).toEqual([
      [TOKENS.accessToken, mapRequest, signal],
      [SECOND_TOKENS.accessToken, mapRequest, signal],
    ]);
  });
  it('keeps walking-route card/origin identity across one Auth recovery', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceWalkingRouteRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
      })
      .mockResolvedValueOnce(syntheticNonUserWalkingRouteSuccess);
    const signal = new AbortController().signal;
    await expect(
      subject.runtime.requestSavedPlaceWalkingRoute(
        DETAIL_CARD_ID,
        syntheticNonUserWalkingRouteOrigin,
        signal,
      ),
    ).resolves.toEqual(syntheticNonUserWalkingRouteSuccess);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceWalkingRouteRequester.request.mock.calls).toEqual([
      [TOKENS.accessToken, DETAIL_CARD_ID, syntheticNonUserWalkingRouteOrigin, signal],
      [SECOND_TOKENS.accessToken, DETAIL_CARD_ID, syntheticNonUserWalkingRouteOrigin, signal],
    ]);
  });
  it('retains the favorite revision/body/idempotency identity across automatic auth recovery and never refreshes twice', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    subject.savedPlaceFavoriteRequester.mutate
      .mockResolvedValueOnce(rejected)
      .mockResolvedValueOnce(favoriteSuccess);
    const signal = new AbortController().signal;
    await expect(
      subject.runtime.requestSavedPlaceFavorite(DETAIL_CARD_ID, 2, true, key, signal),
    ).resolves.toEqual(favoriteSuccess);
    expect(subject.savedPlaceFavoriteRequester.mutate.mock.calls).toEqual([
      [TOKENS.accessToken, DETAIL_CARD_ID, 2, true, key, signal],
      [SECOND_TOKENS.accessToken, DETAIL_CARD_ID, 2, true, key, signal],
    ]);
    subject.api.refresh.mockClear();
    subject.savedPlaceFavoriteRequester.read.mockResolvedValue(rejected);
    await expect(
      subject.runtime.requestSavedPlaceFavoriteState(DETAIL_CARD_ID, signal),
    ).resolves.toEqual(rejected);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceFavoriteRequester.read).toHaveBeenCalledTimes(2);
  });
  it('discards late private completions after caller cancellation and principal invalidation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    let finishMap!: (value: unknown) => void;
    let finishFavorite!: (value: unknown) => void;
    subject.savedPlaceMapRequester.request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishMap = resolve;
        }),
    );
    subject.savedPlaceFavoriteRequester.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishFavorite = resolve;
        }),
    );
    const abort = new AbortController();
    const map = subject.runtime.requestSavedPlaceMapPreview(mapRequest, abort.signal);
    const favorite = subject.runtime.requestSavedPlaceFavorite(
      DETAIL_CARD_ID,
      2,
      true,
      key,
      new AbortController().signal,
    );
    abort.abort();
    subject.runtime.invalidatePrincipalBindings();
    finishMap(mapSuccess);
    finishFavorite(favoriteSuccess);
    await expect(map).resolves.toEqual({ kind: 'failure', reason: 'AUTH' });
    await expect(favorite).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });
  });
  it('distinguishes pre-dispatch favorite unavailability and accepts same-lineage token rotation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());

    subject.runtime.invalidatePrincipalBindings();
    await expect(
      subject.runtime.requestSavedPlaceFavorite(
        DETAIL_CARD_ID,
        2,
        true,
        key,
        new AbortController().signal,
      ),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
    expect(subject.savedPlaceFavoriteRequester.mutate).not.toHaveBeenCalled();

    const active = await fixture();
    await openLogin(active);
    await active.runtime.handleLink(membershipLink());
    let finishFavorite!: (value: typeof favoriteSuccess) => void;
    active.savedPlaceFavoriteRequester.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishFavorite = resolve;
        }),
    );
    const pending = active.runtime.requestSavedPlaceFavorite(
      DETAIL_CARD_ID,
      2,
      true,
      key,
      new AbortController().signal,
    );
    await vi.waitFor(() => expect(active.savedPlaceFavoriteRequester.mutate).toHaveBeenCalled());
    active.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await expect(active.runtime.refresh()).resolves.toBe(true);
    finishFavorite(favoriteSuccess);
    await expect(pending).resolves.toEqual(favoriteSuccess);
  });
  it('recent visits reuses bounded Auth recovery and rejects late foreground/private-owner data', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const success = {
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 11,
        visits: [],
      },
    };
    subject.savedPlaceLibraryRequester.requestRecentVisits
      .mockResolvedValueOnce(rejected)
      .mockResolvedValueOnce(success);
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const signal = new AbortController().signal;
    await expect(subject.runtime.requestSavedPlaceRecentVisits(signal)).resolves.toEqual(success);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceLibraryRequester.requestRecentVisits.mock.calls).toEqual([
      [TOKENS.accessToken, signal],
      [SECOND_TOKENS.accessToken, signal],
    ]);
    let finish!: (value: unknown) => void;
    subject.savedPlaceLibraryRequester.requestRecentVisits.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    const late = subject.runtime.requestSavedPlaceRecentVisits(signal);
    await vi.waitFor(() =>
      expect(subject.savedPlaceLibraryRequester.requestRecentVisits).toHaveBeenCalledTimes(3),
    );
    const lease = subject.runtime.invalidatePrincipalBindings();
    await subject.runtime.onForeground(lease);
    finish(success);
    await expect(late).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });
  it('fences library reads and mutations across background foreground principal epochs', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());

    let finishList!: (value: unknown) => void;
    subject.savedPlaceLibraryRequester.requestList.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishList = resolve;
        }),
    );
    const listSignal = new AbortController().signal;
    const list = subject.runtime.requestSavedPlaceLibrary({}, false, listSignal);
    await vi.waitFor(() =>
      expect(subject.savedPlaceLibraryRequester.requestList).toHaveBeenCalled(),
    );
    const firstLease = subject.runtime.invalidatePrincipalBindings();
    await expect(subject.runtime.onForeground(firstLease)).resolves.toMatchObject({
      outcome: 'SAME',
    });
    finishList({ kind: 'success', value: {} });
    await expect(list).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });

    let finishFavorite!: (value: unknown) => void;
    subject.savedPlaceFavoriteRequester.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishFavorite = resolve;
        }),
    );
    const mutationSignal = new AbortController().signal;
    const favorite = subject.runtime.requestSavedPlaceLibraryFavorite(
      DETAIL_CARD_ID,
      2,
      true,
      key,
      false,
      mutationSignal,
    );
    await vi.waitFor(() => expect(subject.savedPlaceFavoriteRequester.mutate).toHaveBeenCalled());
    const secondLease = subject.runtime.invalidatePrincipalBindings();
    await expect(subject.runtime.onForeground(secondLease)).resolves.toMatchObject({
      outcome: 'SAME',
    });
    finishFavorite({ kind: 'success', value: favoriteSuccess.value });
    await expect(favorite).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });

    const inactiveLease = subject.runtime.invalidatePrincipalBindings();
    const before = subject.savedPlaceLibraryRequester.requestList.mock.calls.length;
    await expect(
      subject.runtime.requestSavedPlaceLibrary({}, false, new AbortController().signal),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
    expect(subject.savedPlaceLibraryRequester.requestList).toHaveBeenCalledTimes(before);
    await subject.runtime.onForeground(inactiveLease);
  });
  it('accepts a library completion after same-lineage access-token rotation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    let finishList!: (value: unknown) => void;
    subject.savedPlaceLibraryRequester.requestList.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishList = resolve;
        }),
    );
    const signal = new AbortController().signal;
    const pending = subject.runtime.requestSavedPlaceLibrary({}, false, signal);
    await vi.waitFor(() =>
      expect(subject.savedPlaceLibraryRequester.requestList).toHaveBeenCalled(),
    );
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    await expect(subject.runtime.refresh()).resolves.toBe(true);
    finishList({ kind: 'success', value: {} });
    await expect(pending).resolves.toEqual({ kind: 'success', value: {} });
    expect(subject.savedPlaceLibraryRequester.requestList).toHaveBeenCalledWith(
      TOKENS.accessToken,
      {},
      signal,
    );
  });

  it('replays a parallel late old-token library 401 with the shared refresh successor', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const oldTokenResolvers: Array<(value: typeof rejected) => void> = [];
    subject.savedPlaceLibraryRequester.requestList.mockImplementation((accessToken) => {
      if (accessToken === SECOND_TOKENS.accessToken) {
        return Promise.resolve({ kind: 'success', value: {} });
      }
      return new Promise((resolve) => oldTokenResolvers.push(resolve));
    });
    const signalA = new AbortController().signal;
    const signalB = new AbortController().signal;
    const first = subject.runtime.requestSavedPlaceLibrary({}, false, signalA);
    const second = subject.runtime.requestSavedPlaceLibrary({}, false, signalB);
    await vi.waitFor(() => expect(oldTokenResolvers).toHaveLength(2));

    oldTokenResolvers[0]!(rejected);
    await expect(first).resolves.toMatchObject({
      kind: 'auth',
      projection: { result: 'auto-auth-once', maxAttempts: 1 },
    });
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    await expect(subject.runtime.refreshSavedPlaceSession(epoch)).resolves.toBe('completed');
    oldTokenResolvers[1]!(rejected);

    await expect(second).resolves.toEqual({ kind: 'success', value: {} });
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceLibraryRequester.requestList.mock.calls).toEqual([
      [TOKENS.accessToken, {}, signalA],
      [TOKENS.accessToken, {}, signalB],
      [SECOND_TOKENS.accessToken, {}, signalB],
    ]);
  });

  it('keeps a parallel mutation tuple exact when a shared refresh wins before its late 401', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const oldTokenResolvers: Array<(value: typeof rejected) => void> = [];
    subject.savedPlaceFavoriteRequester.mutate.mockImplementation((accessToken) => {
      if (accessToken === SECOND_TOKENS.accessToken) {
        return Promise.resolve(favoriteSuccess);
      }
      return new Promise((resolve) => oldTokenResolvers.push(resolve));
    });
    const signalA = new AbortController().signal;
    const signalB = new AbortController().signal;
    const first = subject.runtime.requestSavedPlaceLibraryFavorite(
      DETAIL_CARD_ID,
      2,
      true,
      key,
      false,
      signalA,
    );
    const second = subject.runtime.requestSavedPlaceLibraryFavorite(
      DETAIL_CARD_ID,
      2,
      true,
      key,
      false,
      signalB,
    );
    await vi.waitFor(() => expect(oldTokenResolvers).toHaveLength(2));

    oldTokenResolvers[0]!(rejected);
    await expect(first).resolves.toMatchObject({
      kind: 'auth',
      projection: { result: 'auto-auth-once', maxAttempts: 1 },
    });
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    await expect(subject.runtime.refreshSavedPlaceSession(epoch)).resolves.toBe('completed');
    oldTokenResolvers[1]!(rejected);

    await expect(second).resolves.toEqual(favoriteSuccess);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(subject.savedPlaceFavoriteRequester.mutate.mock.calls).toEqual([
      [TOKENS.accessToken, DETAIL_CARD_ID, 2, true, key, signalA],
      [TOKENS.accessToken, DETAIL_CARD_ID, 2, true, key, signalB],
      [SECOND_TOKENS.accessToken, DETAIL_CARD_ID, 2, true, key, signalB],
    ]);
  });
});

import { AuthenticatedNativeSavedPlaceMapPreviewRequester } from './saved-place-map-preview-request';
import { createSavedPlaceMapPreviewRuntime } from '../map/saved-place-map-preview-runtime';
it('map request settles by the page deadline while automatic Auth recovery is pending', async () => {
  vi.useFakeTimers();
  try {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const raw = JSON.stringify(problem('AUTH_ACCESS_EXPIRED').problem);
    const transport = vi.fn(
      async () =>
        new Response(raw, { status: 401, headers: { 'Content-Type': 'application/problem+json' } }),
    );
    const actualRequester = new AuthenticatedNativeSavedPlaceMapPreviewRequester({
      apiOrigin: 'https://api.pinpop.example',
      fetch: transport as typeof fetch,
    });
    subject.savedPlaceMapRequester.request.mockImplementation(
      actualRequester.request.bind(actualRequester),
    );
    let finishRefresh!: (value: typeof SECOND_TOKENS) => void;
    subject.api.refresh.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishRefresh = resolve;
        }),
    );
    let pending: Promise<unknown> | null = null;
    let signal: AbortSignal | undefined;
    const map = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: subject.runtime.getSavedPlacePrincipalEpoch,
      request: (request, incoming) => {
        signal = incoming;
        pending = subject.runtime.requestSavedPlaceMapPreview(request, incoming!);
        return pending as never;
      },
    });
    map.start(subject.runtime.getSavedPlacePrincipalEpoch());
    await vi.advanceTimersByTimeAsync(8000);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    const observed = { phase: map.snapshot().phase, aborted: signal?.aborted };
    finishRefresh(SECOND_TOKENS);
    await pending;
    expect(map.snapshot().phase).toBe('ERROR');
    expect(transport).toHaveBeenCalledOnce();
    map.dispose();
    expect(observed).toEqual({ phase: 'ERROR', aborted: true });
  } finally {
    vi.useRealTimers();
  }
});

describe('Native courses reuse the actual Auth session fence and one automatic recovery', () => {
  const operations = [
    ...courseTestReads.map((row) => ({ label: row.request.kind, read: row, mutation: null })),
    ...courseTestMutations.map((row) => ({ label: row.input.action, read: null, mutation: row })),
  ];
  const run = (
    subject: RuntimeFixture,
    row: (typeof operations)[number],
    onDispatched?: () => void,
  ) =>
    row.read !== null
      ? subject.runtime.requestSavedPlaceCourse(row.read.request, new AbortController().signal)
      : subject.runtime.mutateSavedPlaceCourse(
          row.mutation!.snapshot,
          new AbortController().signal,
          onDispatched,
        );
  const rejected = {
    kind: 'auth',
    problem: problem('AUTH_ACCESS_EXPIRED').problem,
    retryNotBeforeEpochMs: null,
  } as const;
  const wire = (subject: RuntimeFixture, row: (typeof operations)[number], recover: boolean) => {
    const transport = vi.fn<typeof fetch>(async (_url, init) => {
      const expired =
        !recover ||
        new Headers(init?.headers).get('Authorization') === 'Bearer ' + TOKENS.accessToken;
      return expired
        ? courseTestResponse(rejected.problem, 401, {
            'Content-Type': 'application/problem+json;charset=UTF-8',
            'Cache-Control': 'no-store',
          })
        : courseTestResponse(
            row.read?.value ?? row.mutation!.receipt,
            row.read !== null
              ? 200
              : SAVED_PLACE_COURSE_MUTATION_STATUS[row.mutation!.snapshot.action],
          );
    });
    const actual = new AuthenticatedNativeCourseScheduleRequester({
      apiOrigin: 'https://api.pinpop.test',
      fetch: transport as typeof fetch,
    });
    subject.courseScheduleRequester.read.mockImplementation(actual.read.bind(actual));
    subject.courseScheduleRequester.mutate.mockImplementation(actual.mutate.bind(actual));
    return transport;
  };

  it.each(operations)(
    'prepares the existing policy-consent state for $label without accepting or replaying',
    async (row) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      const owner = subject.runtime.getCourseOwnerGeneration(),
        accountCalls = subject.api.me.mock.calls.length;
      subject.api.me.mockResolvedValueOnce({ ...ACCOUNT, policyAcceptanceRequired: true });
      const rejectedPolicy = {
        kind: 'auth',
        problem: problem('AUTH_POLICY_ACCEPTANCE_REQUIRED').problem,
        retryNotBeforeEpochMs: null,
      } as const;
      let requestCount = 0;
      const transport = vi.fn<typeof fetch>(async () =>
        ++requestCount === 1
          ? courseTestResponse(rejectedPolicy.problem, 403, {
              'Content-Type': 'application/problem+json',
              'Cache-Control': 'no-store',
            })
          : courseTestResponse(
              row.read?.value ?? row.mutation!.receipt,
              row.read !== null
                ? 200
                : SAVED_PLACE_COURSE_MUTATION_STATUS[row.mutation!.snapshot.action],
            ),
      );
      const actual = new AuthenticatedNativeCourseScheduleRequester({
        apiOrigin: 'https://api.pinpop.test',
        fetch: transport as typeof fetch,
      });
      subject.courseScheduleRequester.read.mockImplementation(actual.read.bind(actual));
      subject.courseScheduleRequester.mutate.mockImplementation(actual.mutate.bind(actual));
      expect(await run(subject, row)).toEqual(rejectedPolicy);
      expect(subject.runtime.getSnapshot().phase).toBe('policy-required');
      expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
      expect(subject.api.me).toHaveBeenCalledTimes(accountCalls + 1);
      expect(subject.api.refresh).not.toHaveBeenCalled();
      expect(subject.api.acceptPolicy).not.toHaveBeenCalled();
      expect(transport).toHaveBeenCalledOnce();
      const onReturn = vi.fn();
      subject.runtime.setReturnHandler(onReturn);
      expect(
        await subject.runtime.prepareSavedPlacePolicyConsent(
          subject.runtime.getSavedPlacePrincipalEpoch(),
          'me',
          71,
        ),
      ).toBe(true);
      expect(subject.api.me).toHaveBeenCalledTimes(accountCalls + 1);
      await subject.runtime.acceptCurrentPolicy(true);
      expect(onReturn).toHaveBeenCalledExactlyOnceWith({
        target: 'me',
        presentationGeneration: 71,
      });
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
      expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
      expect(transport).toHaveBeenCalledOnce();
      expect(await run(subject, row)).toEqual({
        kind: 'success',
        value: row.read?.value ?? row.mutation!.receipt,
      });
      expect(transport).toHaveBeenCalledTimes(2);
      if (row.mutation !== null) {
        expect(transport.mock.calls[1]![1]!.body).toBe(row.mutation.snapshot.body);
        for (const [key, value] of Object.entries(row.mutation.snapshot.headers))
          expect(new Headers(transport.mock.calls[1]![1]!.headers).get(key)).toBe(value);
      }
    },
  );

  it.each(operations.flatMap((row) => [true, false].map((recover) => ({ ...row, recover }))))(
    'recovers $label once through its real HTTP adapter; success $recover',
    async (row) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      const owner = subject.runtime.getCourseOwnerGeneration();
      subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
      const transport = wire(subject, row, row.recover);
      const result = await run(subject, row);
      expect(result).toEqual(
        row.recover
          ? { kind: 'success', value: row.read?.value ?? row.mutation!.receipt }
          : rejected,
      );
      expect(subject.api.refresh).toHaveBeenCalledOnce();
      expect(transport).toHaveBeenCalledTimes(2);
      const first = transport.mock.calls[0]!,
        second = transport.mock.calls[1]!;
      expect(second[0]).toBe(first[0]);
      expect(second[1]).toEqual({
        ...first[1],
        headers: { ...first[1]!.headers, Authorization: 'Bearer ' + SECOND_TOKENS.accessToken },
        signal: expect.any(AbortSignal),
      });
      if (row.mutation !== null) {
        expect(second[1]!.body).toBe(row.mutation.snapshot.body);
        for (const [key, value] of Object.entries(row.mutation.snapshot.headers))
          expect(new Headers(second[1]!.headers).get(key)).toBe(value);
      }
      expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
    },
  );

  it.each(operations)('does not replay $label when automatic recovery fails', async (row) => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.api.refresh.mockRejectedValueOnce(problem('AUTH_REFRESH_EXPIRED'));
    const transport = wire(subject, row, true);
    expect((await run(subject, row)).kind).not.toBe('success');
    expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(transport).toHaveBeenCalledOnce();
  });

  it.each(operations)(
    'does not replay $label when logout invalidates ownership during refresh',
    async (row) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      const owner = subject.runtime.getCourseOwnerGeneration();
      let release!: (tokens: NativeSessionTokens) => void;
      subject.api.refresh.mockImplementationOnce(
        () =>
          new Promise<NativeSessionTokens>((resolve) => {
            release = resolve;
          }),
      );
      const transport = wire(subject, row, true);
      const work = run(subject, row);
      for (let i = 0; i < 60 && release === undefined; i++) await Promise.resolve();
      expect(subject.api.refresh).toHaveBeenCalledOnce();
      const logout = subject.runtime.logout('current');
      expect(subject.runtime.getCourseOwnerGeneration()).not.toBe(owner);
      release(SECOND_TOKENS);
      expect((await work).kind).not.toBe('success');
      await logout;
      expect(transport).toHaveBeenCalledOnce();
    },
  );

  it.each(operations)(
    'joins an existing same-owner refresh before dispatching $label with the original request',
    async (row) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      const owner = subject.runtime.getCourseOwnerGeneration();
      let release!: (tokens: NativeSessionTokens) => void;
      subject.api.refresh.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            release = resolve;
          }),
      );
      const refreshing = subject.runtime.refresh();
      await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledOnce());
      const onDispatched = vi.fn();
      const transport = wire(subject, row, true),
        work = run(subject, row, onDispatched);
      await Promise.resolve();
      expect(transport).not.toHaveBeenCalled();
      expect(onDispatched).not.toHaveBeenCalled();
      release(SECOND_TOKENS);
      await refreshing;
      expect(await work).toEqual({
        kind: 'success',
        value: row.read?.value ?? row.mutation!.receipt,
      });
      expect(transport).toHaveBeenCalledOnce();
      expect(subject.api.refresh).toHaveBeenCalledOnce();
      expect(onDispatched).toHaveBeenCalledTimes(row.mutation === null ? 0 : 1);
      const [url, init] = transport.mock.calls[0]!;
      expect(new Headers(init!.headers).get('Authorization')).toBe(
        'Bearer ' + SECOND_TOKENS.accessToken,
      );
      if (row.mutation !== null) {
        expect(url).toBe('https://api.pinpop.test' + row.mutation.snapshot.path);
        expect(init!.body).toBe(row.mutation.snapshot.body);
        for (const [key, value] of Object.entries(row.mutation.snapshot.headers))
          expect(new Headers(init!.headers).get(key)).toBe(value);
      }
      expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
    },
  );
  it.each(['failure', 'abort', 'logout'] as const)(
    'does not dispatch a waiting mutation after pre-existing refresh %s',
    async (outcome) => {
      const subject = await fixture();
      await openLogin(subject);
      await subject.runtime.handleLink(membershipLink());
      let release!: (tokens: NativeSessionTokens) => void, reject!: (error: unknown) => void;
      subject.api.refresh.mockImplementationOnce(
        () =>
          new Promise((resolve, fail) => {
            release = resolve;
            reject = fail;
          }),
      );
      const refreshing = subject.runtime.refresh();
      await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledOnce());
      const row = operations.find((operation) => operation.label === 'DELETE_COURSE')!;
      const transport = wire(subject, row, true),
        caller = new AbortController();
      const onDispatched = vi.fn();
      const work = subject.runtime.mutateSavedPlaceCourse(
        row.mutation!.snapshot,
        caller.signal,
        onDispatched,
      );
      const logout = outcome === 'logout' ? subject.runtime.logout('current') : null;
      if (outcome === 'abort') caller.abort();
      if (outcome === 'failure') reject(problem('AUTH_REFRESH_EXPIRED'));
      else release(SECOND_TOKENS);
      await refreshing;
      await logout;
      expect(await work).toMatchObject({ kind: 'transport', outcomeUnknown: false });
      expect(transport).not.toHaveBeenCalled();
      expect(onDispatched).not.toHaveBeenCalled();
      expect(subject.api.refresh).toHaveBeenCalledOnce();
    },
  );
  it('keeps the logical course owner through SAME foreground refresh and fences a dispatched stale mutation', async () => {
    const subject = await fixture();
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    const owner = subject.runtime.getCourseOwnerGeneration();
    let release!: (value: unknown) => void;
    subject.courseScheduleRequester.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          release = resolve;
        }),
    );
    const write = subject.runtime.mutateSavedPlaceCourse(
      courseTestMutations[2]!.snapshot,
      new AbortController().signal,
    );
    const lease = subject.runtime.invalidatePrincipalBindings();
    expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
    release({ kind: 'success', value: courseTestMutations[2]!.receipt });
    expect(await write).toEqual({ kind: 'transport', reason: 'aborted', outcomeUnknown: true });
    subject.nowMs = Date.parse('2026-08-15T07:46:00Z');
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    expect(await subject.runtime.onForeground(lease)).toMatchObject({ outcome: 'SAME' });
    expect(subject.runtime.getCourseOwnerGeneration()).toBe(owner);
    expect(subject.courseScheduleRequester.mutate).toHaveBeenCalledOnce();
  });

  it('dispatches no private course request while logged out or bindings are suspended', async () => {
    const subject = await fixture();
    await subject.runtime.boot();
    for (const row of operations) expect((await run(subject, row)).kind).toBe('transport');
    await subject.runtime.startLogin('me');
    await subject.runtime.handleLink(membershipLink());
    subject.runtime.invalidatePrincipalBindings();
    for (const row of operations) expect((await run(subject, row)).kind).toBe('transport');
    expect(subject.courseScheduleRequester.read).not.toHaveBeenCalled();
    expect(subject.courseScheduleRequester.mutate).not.toHaveBeenCalled();
  });
});

describe('Apple Native flow reuses opaque session custody', () => {
  async function appleFixture() {
    const subject = await fixture(undefined, true);
    subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
    await subject.runtime.boot();
    return subject;
  }
  it('uses OS availability only when enabled and never invalidates on availability failure', async () => {
    const off = await fixture();
    await off.runtime.prepareAppleLogin();
    await off.runtime.startAppleLogin();
    expect(off.apple.isAvailable).not.toHaveBeenCalled();
    expect(off.api.appleBootstrap).not.toHaveBeenCalled();
    const subject = await appleFixture();
    subject.apple.isAvailable.mockRejectedValue(new Error('unavailable'));
    await subject.runtime.prepareAppleLogin();
    expect(subject.runtime.getAppleAvailable()).toBe(false);
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'none' });
    expect(subject.api.withdraw).not.toHaveBeenCalled();
  });
  it('keeps proof memory-only and locks both providers until the one completion finishes', async () => {
    const subject = await appleFixture();
    let resolve!: (value: unknown) => void;
    const result = {
      schemaVersion: '1',
      kind: 'membership-ticket',
      ticket: MEMBERSHIP_TICKET,
      expiresAt: '2026-08-15T07:30:30Z',
      returnTarget: 'me',
    };
    subject.api.completeAppleLogin.mockClear();
    subject.api.completeAppleLogin.mockImplementationOnce(
      () =>
        new Promise((accept) => {
          resolve = accept;
        }),
    );
    const navigate = vi.fn();
    subject.runtime.setReturnHandler(navigate);
    const first = subject.runtime.startAppleLogin('me', 19);
    await vi.waitFor(() => expect(subject.api.completeAppleLogin).toHaveBeenCalledTimes(1));
    const second = subject.runtime.startLogin();
    const third = subject.runtime.startAppleLogin();
    expect(subject.secure.size).toBe(0);
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.browser.openAuthorization).not.toHaveBeenCalled();
    expect(subject.api.startLogin).not.toHaveBeenCalled();
    expect(subject.apple.authenticate).toHaveBeenCalledWith({
      state: 'A'.repeat(43),
      nonce: 'B'.repeat(42) + 'A',
    });
    resolve(result);
    await Promise.all([first, second, third]);
    expect(subject.api.completeAppleLogin).toHaveBeenCalledTimes(1);
    expect(subject.runtime.getProvider()).toBe('apple');
    expect(navigate).toHaveBeenCalledExactlyOnceWith({ target: 'me', presentationGeneration: 19 });
    const raw = subject.secure.get(NATIVE_AUTH_VAULT_KEY)!;
    expect(JSON.parse(raw)).toEqual({
      schemaVersion: '1',
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: null,
    });
    expect(raw).not.toContain('synthetic-code');
    expect(raw).not.toContain('e30.e30.c2ln');
    expect(subject.events.indexOf('api-confirm')).toBeGreaterThan(
      subject.events.lastIndexOf(`secure-write:${NATIVE_AUTH_VAULT_KEY}`),
    );
  });
  it.each(['cancelled', 'wrong-state', 'expired', 'os-failure'])(
    'does not complete or persist proof after %s',
    async (mode) => {
      const subject = await appleFixture();
      if (mode === 'cancelled') subject.apple.authenticate.mockResolvedValue({ kind: 'cancelled' });
      if (mode === 'wrong-state')
        subject.apple.authenticate.mockResolvedValue({
          kind: 'credential',
          state: 'C'.repeat(43),
          authorizationCode: 'synthetic-code',
          identityToken: 'e30.e30.c2ln',
        });
      if (mode === 'expired')
        subject.apple.authenticate.mockImplementation(async () => {
          subject.nowMs += 600_000;
          return {
            kind: 'credential',
            state: 'A'.repeat(43),
            authorizationCode: 'synthetic-code',
            identityToken: 'e30.e30.c2ln',
          };
        });
      if (mode === 'os-failure')
        subject.apple.authenticate.mockRejectedValue(new Error('private provider error'));
      await subject.runtime.startAppleLogin();
      expect(subject.api.completeAppleLogin).not.toHaveBeenCalled();
      expect(subject.secure.size).toBe(0);
      expect(JSON.stringify(subject.runtime.getSnapshot())).not.toContain('private provider error');
      expect(subject.runtime.getSnapshot().phase).toBe(
        mode === 'cancelled' ? 'anonymous' : 'retryable-error',
      );
    },
  );
  it('never replays an uncertain Apple code exchange; retry starts fresh OS authentication', async () => {
    const subject = await appleFixture();
    subject.api.completeAppleLogin.mockRejectedValueOnce(new NativeAuthApiFailure('transport'));
    await subject.runtime.startAppleLogin();
    expect(subject.api.completeAppleLogin).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.runtime.getSnapshot()).toMatchObject({ retryAction: 'apple-login' });
    await subject.runtime.retry();
    expect(subject.api.startAppleLogin).toHaveBeenCalledTimes(2);
    expect(subject.apple.authenticate).toHaveBeenCalledTimes(2);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it('restores Apple signup with its bootstrap and blocks unrelated Kakao callback takeover', async () => {
    const subject = await appleFixture();
    subject.api.completeAppleLogin.mockResolvedValue({
      schemaVersion: '1',
      kind: 'signup-policy-required',
      signupTicket: SIGNUP_TICKET,
      expiresAt: '2026-08-15T07:40:00Z',
      returnTarget: 'me',
    });
    await subject.runtime.startAppleLogin();
    expect(subject.vault.snapshot().handoff?.provider).toBe('apple');
    await subject.runtime.handleLink(membershipLink());
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();
    const restored = await fixture(undefined, true);
    restored.secure.set(NATIVE_AUTH_VAULT_KEY, subject.secure.get(NATIVE_AUTH_VAULT_KEY)!);
    restored.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
    const navigate = vi.fn();
    restored.runtime.setReturnHandler(navigate);
    await restored.runtime.boot();
    expect(restored.api.bootstrap).not.toHaveBeenCalled();
    expect(restored.runtime.getProvider()).toBe('apple');
    expect(restored.runtime.getSnapshot().phase).toBe('signup-policy-required');
    await restored.runtime.completeSignup(true);
    expect(restored.api.completeSignup).toHaveBeenCalledWith(
      SIGNUP_TICKET,
      'A'.repeat(43),
      expect.objectContaining({ accepted: true }),
    );
    expect(navigate).toHaveBeenCalledExactlyOnceWith({
      target: 'me',
      presentationGeneration: null,
    });
  });
  it('reloads stale Apple signup policy and allows cancellation with admission off', async () => {
    const subject = await appleFixture();
    subject.api.completeAppleLogin.mockResolvedValue({
      schemaVersion: '1',
      kind: 'signup-policy-required',
      signupTicket: SIGNUP_TICKET,
      expiresAt: '2026-08-15T07:40:00Z',
      returnTarget: 'me',
    });
    await subject.runtime.startAppleLogin();
    subject.api.completeSignup.mockRejectedValueOnce(problem('AUTH_POLICY_VERSION_STALE'));
    await subject.runtime.completeSignup(true);
    expect(subject.runtime.getSnapshot().phase).toBe('signup-policy-required');
    subject.api.appleBootstrap.mockResolvedValue({
      ...BOOTSTRAP,
      provider: 'apple',
      channelReady: false,
    });
    await subject.runtime.cancelSignup();
    expect(subject.api.cancelSignup).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff).toBeNull();
    expect(subject.api.withdraw).not.toHaveBeenCalled();
  });
  it('restores an existing Apple session and reconsent without new-login readiness or navigation', async () => {
    const subject = await appleFixture();
    await subject.runtime.startAppleLogin();
    const restored = await fixture();
    restored.secure.set(NATIVE_AUTH_VAULT_KEY, subject.secure.get(NATIVE_AUTH_VAULT_KEY)!);
    restored.api.me.mockResolvedValue({
      ...ACCOUNT,
      provider: 'apple',
      policyAcceptanceRequired: true,
    });
    restored.api.appleBootstrap.mockResolvedValue({
      ...BOOTSTRAP,
      provider: 'apple',
      channelReady: false,
    });
    const navigate = vi.fn();
    restored.runtime.setReturnHandler(navigate);
    await restored.runtime.boot();
    expect(restored.runtime.getSnapshot().phase).toBe('policy-required');
    expect(navigate).not.toHaveBeenCalled();
    expect(restored.api.bootstrap).not.toHaveBeenCalled();
  });
  it('handles terminal deletion 200 by clearing session and explaining manual Apple unlink', async () => {
    const subject = await appleFixture();
    await subject.runtime.startAppleLogin();
    subject.api.withdraw.mockResolvedValue({ state: 'deleted-provider-action-required' });
    const confirmation = await subject.runtime.prepareWithdrawal();
    await subject.runtime.confirmWithdrawal(confirmation!);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'anonymous',
      notice: 'deleted-provider-action-required',
    });
    expect(subject.vault.snapshot().refresh).toBeNull();
    expect(subject.runtime.currentAccessToken()).toBeNull();
  });
  it('rejects stale completion after local cleanup without overwriting a newer Kakao owner', async () => {
    const subject = await appleFixture();
    let resolve!: (value: unknown) => void;
    const completed = {
      schemaVersion: '1',
      kind: 'membership-ticket',
      ticket: MEMBERSHIP_TICKET,
      expiresAt: '2026-08-15T07:30:30Z',
      returnTarget: 'me',
    };
    subject.api.completeAppleLogin.mockClear();
    subject.api.completeAppleLogin.mockImplementationOnce(
      () =>
        new Promise((accept) => {
          resolve = accept;
        }),
    );
    const old = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.api.completeAppleLogin).toHaveBeenCalledTimes(1));
    await subject.runtime.clearLocalSession();
    subject.api.me.mockResolvedValue(ACCOUNT);
    await subject.runtime.startLogin();
    await subject.runtime.handleLink(membershipLink());
    const record = subject.secure.get(NATIVE_AUTH_VAULT_KEY);
    resolve(completed);
    await old;
    expect(subject.secure.get(NATIVE_AUTH_VAULT_KEY)).toBe(record);
    expect(subject.runtime.getProvider()).toBe('kakao');
    await subject.runtime.handleAppleRevocation();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it('invalidates current Apple sessions/caches on revoke, including SecureStore failure, without account deletion', async () => {
    const subject = await appleFixture();
    await subject.runtime.startAppleLogin();
    const generation = subject.runtime.getSavedPlacePrincipalEpoch();
    subject.failSecureRemove = true;
    await subject.runtime.handleAppleRevocation();
    expect(subject.runtime.currentAccessToken()).toBeNull();
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBeGreaterThan(generation);
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'anonymous',
      notice: 'apple-revoked-storage',
    });
    await subject.runtime.startLogin();
    expect(subject.api.startLogin).not.toHaveBeenCalled();
    expect(subject.api.withdraw).not.toHaveBeenCalled();
    expect(subject.api.logout).not.toHaveBeenCalled();
    subject.failSecureRemove = false;
    await subject.runtime.clearLocalSession();
    expect(subject.vault.snapshot().refresh).toBeNull();
  });
  it('retires in-flight Apple proof and preserves ambient Kakao on revoke', async () => {
    const subject = await appleFixture();
    subject.api.me.mockResolvedValue(ACCOUNT);
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    let resolve!: (value: unknown) => void;
    subject.apple.authenticate.mockImplementationOnce(
      () =>
        new Promise((accept) => {
          resolve = accept;
        }),
    );
    const old = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.apple.authenticate).toHaveBeenCalledTimes(1));
    await subject.runtime.handleAppleRevocation();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    expect(subject.runtime.getProvider()).toBe('kakao');
    resolve({
      kind: 'credential',
      state: 'A'.repeat(43),
      authorizationCode: 'synthetic-code',
      identityToken: 'e30.e30.c2ln',
    });
    await old;
    expect(subject.api.completeAppleLogin).not.toHaveBeenCalled();
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(TOKENS.refreshToken);
  });
  it('ignores revoke before vault initialization and fences revoke during session confirmation', async () => {
    const early = await fixture(undefined, true);
    await expect(early.runtime.handleAppleRevocation()).resolves.toBeUndefined();
    const subject = await appleFixture();
    let finish!: () => void;
    subject.api.confirm.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve;
        }),
    );
    const flight = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.api.confirm).toHaveBeenCalledTimes(1));
    await subject.runtime.handleAppleRevocation();
    finish();
    await flight;
    expect(subject.runtime.currentAccessToken()).toBeNull();
    expect(subject.api.me).not.toHaveBeenCalled();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'apple-revoked' });
  });
  it('uses existing residual-session handling when SecureStore cannot save the issued refresh', async () => {
    const subject = await appleFixture();
    subject.api.exchangeTicket.mockImplementationOnce(async () => {
      subject.failSecureWrite = true;
      return TOKENS;
    });
    await subject.runtime.startAppleLogin();
    expect(subject.api.confirm).not.toHaveBeenCalled();
    expect(subject.api.logout).toHaveBeenCalledWith(TOKENS.accessToken, 'current');
    expect(subject.runtime.currentAccessToken()).toBeNull();
  });
});

it('keeps Apple fresh-login retries on Apple for both ticket and signup terminal errors', async () => {
  for (const signup of [false, true]) {
    const subject = await fixture(undefined, true);
    await subject.runtime.boot();
    subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
    if (signup) {
      subject.api.completeAppleLogin.mockResolvedValue({
        schemaVersion: '1',
        kind: 'signup-policy-required',
        signupTicket: SIGNUP_TICKET,
        expiresAt: '2026-08-15T07:40:00Z',
        returnTarget: 'me',
      });
      subject.api.completeSignup.mockRejectedValueOnce(problem('AUTH_INTERNAL_RETRYABLE'));
    } else subject.api.exchangeTicket.mockRejectedValueOnce(problem('AUTH_INTERNAL_RETRYABLE'));
    await subject.runtime.startAppleLogin();
    if (signup) await subject.runtime.completeSignup(true);
    expect(subject.runtime.getSnapshot()).toMatchObject({ retryAction: 'apple-login' });
    await subject.runtime.retry();
    expect(subject.apple.authenticate).toHaveBeenCalledTimes(2);
    expect(subject.api.startLogin).not.toHaveBeenCalled();
  }
});

it('carries provisional Apple ownership through confirmation refresh and ignores late account publication', async () => {
  const subject = await fixture(undefined, true);
  await subject.runtime.boot();
  subject.api.confirm.mockRejectedValueOnce(problem('AUTH_ACCESS_EXPIRED'));
  subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
  let resolve!: (value: unknown) => void;
  subject.api.me.mockImplementationOnce(
    () =>
      new Promise((accept) => {
        resolve = accept;
      }),
  );
  const flight = subject.runtime.startAppleLogin();
  await vi.waitFor(() => expect(subject.api.me).toHaveBeenCalledTimes(1));
  await subject.runtime.handleAppleRevocation();
  resolve({ ...ACCOUNT, provider: 'apple' });
  await flight;
  expect(subject.runtime.currentAccessToken()).toBeNull();
  expect(subject.vault.snapshot().refresh).toBeNull();
  expect(subject.runtime.getSnapshot().phase).toBe('anonymous');
});

it('does not revive a revoked signup on foreground after storage failure; retry clears only selected handoff', async () => {
  const subject = await fixture(undefined, true);
  await subject.runtime.boot();
  subject.api.completeAppleLogin.mockResolvedValue({
    schemaVersion: '1',
    kind: 'signup-policy-required',
    signupTicket: SIGNUP_TICKET,
    expiresAt: '2026-08-15T07:40:00Z',
    returnTarget: 'me',
  });
  await subject.runtime.startAppleLogin();
  subject.failSecureRemove = true;
  await subject.runtime.handleAppleRevocation();
  const count = subject.api.appleBootstrap.mock.calls.length;
  await subject.runtime.onForeground();
  await subject.runtime.completeSignup(true);
  expect(subject.runtime.getSnapshot()).toEqual({
    phase: 'anonymous',
    notice: 'apple-revoked-storage',
  });
  // Foreground checks button readiness once, without reviving the revoked signup.
  expect(subject.api.appleBootstrap).toHaveBeenCalledTimes(count + 1);
  expect(subject.api.completeSignup).not.toHaveBeenCalled();
  subject.failSecureRemove = false;
  await subject.runtime.retry();
  expect(subject.vault.snapshot().handoff).toBeNull();
  expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'apple-revoked' });
});

it('allows a new login immediately after revocation while the old OS sheet is unresolved', async () => {
  const subject = await fixture(undefined, true);
  await subject.runtime.boot();
  let finish!: (value: unknown) => void;
  subject.apple.authenticate.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  );
  const previous = subject.runtime.startAppleLogin();
  await vi.waitFor(() => expect(subject.apple.authenticate).toHaveBeenCalledTimes(1));
  await subject.runtime.handleAppleRevocation();
  await subject.runtime.startLogin();
  expect(subject.api.startLogin).toHaveBeenCalledTimes(1);
  const handoff = subject.vault.snapshot().handoff;
  finish({
    kind: 'credential',
    state: 'A'.repeat(43),
    authorizationCode: 'synthetic-code',
    identityToken: 'e30.e30.c2ln',
  });
  await previous;
  expect(subject.api.completeAppleLogin).not.toHaveBeenCalled();
  expect(subject.vault.snapshot().handoff).toEqual(handoff);
  expect(subject.runtime.getProvider()).toBe('kakao');
});

it('preserves Apple restart after ticket failure and foreground without replaying the old proof', async () => {
  const subject = await fixture(undefined, true);
  await subject.runtime.boot();
  subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
  subject.api.exchangeTicket.mockRejectedValue(new NativeAuthApiFailure('transport'));
  await subject.runtime.startAppleLogin();
  await subject.runtime.onForeground();
  expect(subject.runtime.getSnapshot()).toEqual({ phase: 'login-recovery', returnTarget: 'me' });
  expect(subject.runtime.getProvider()).toBe('apple');
  subject.api.exchangeTicket.mockResolvedValue(TOKENS);
  await subject.runtime.startAppleLogin();
  expect(subject.apple.authenticate).toHaveBeenCalledTimes(2);
  expect(subject.api.startLogin).not.toHaveBeenCalled();
  expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
});

it('discards an interrupted Apple membership handoff on cold boot and requires a fresh OS login', async () => {
  const subject = await fixture(undefined, true);
  await subject.runtime.boot();
  subject.api.exchangeTicket.mockRejectedValue(new NativeAuthApiFailure('transport'));
  await subject.runtime.startAppleLogin();
  expect(subject.vault.snapshot().handoff?.provider).toBe('apple');
  const restored = await fixture(undefined, true);
  restored.secure.set(NATIVE_AUTH_VAULT_KEY, subject.secure.get(NATIVE_AUTH_VAULT_KEY)!);
  await restored.runtime.boot();
  expect(restored.vault.snapshot().handoff).toBeNull();
  expect(restored.api.completeAppleLogin).not.toHaveBeenCalled();
  expect(restored.api.exchangeTicket).not.toHaveBeenCalled();
  await restored.runtime.startAppleLogin();
  expect(restored.apple.authenticate).toHaveBeenCalledTimes(1);
});

it.each(['foreground', 'boot', 'submit-race'])(
  'keeps Apple signup cancellation available with admission off after %s',
  async (entry) => {
    let subject = await fixture(undefined, true);
    await subject.runtime.boot();
    subject.api.completeAppleLogin.mockResolvedValue({
      schemaVersion: '1',
      kind: 'signup-policy-required',
      signupTicket: SIGNUP_TICKET,
      expiresAt: '2026-08-15T07:40:00Z',
      returnTarget: 'me',
    });
    await subject.runtime.startAppleLogin();
    if (entry === 'boot') {
      const restored = await fixture(undefined, true);
      restored.secure.set(NATIVE_AUTH_VAULT_KEY, subject.secure.get(NATIVE_AUTH_VAULT_KEY)!);
      subject = restored;
    }
    subject.api.appleBootstrap.mockResolvedValue({
      ...BOOTSTRAP,
      provider: 'apple',
      channelReady: false,
    });
    if (entry === 'boot') await subject.runtime.boot();
    else if (entry === 'submit-race') {
      subject.api.completeSignup.mockRejectedValueOnce(problem('AUTH_DISABLED'));
      await subject.runtime.completeSignup(true);
    } else await subject.runtime.onForeground();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'signup-policy-required',
      canComplete: false,
    });
    const calls = subject.api.completeSignup.mock.calls.length;
    await subject.runtime.completeSignup(true);
    expect(subject.api.completeSignup).toHaveBeenCalledTimes(calls);
    await subject.runtime.cancelSignup();
    expect(subject.api.cancelSignup).toHaveBeenCalledTimes(1);
    expect(subject.vault.snapshot().handoff).toBeNull();
  },
);

it('preserves selected Apple cleanup and retry after a late ambient Kakao account response', async () => {
  const subject = await fixture(undefined, true);
  await openLogin(subject);
  await subject.runtime.handleLink(membershipLink());
  subject.api.completeAppleLogin.mockResolvedValue({
    schemaVersion: '1',
    kind: 'signup-policy-required',
    signupTicket: SIGNUP_TICKET,
    expiresAt: '2026-08-15T07:40:00Z',
    returnTarget: 'me',
  });
  await subject.runtime.startAppleLogin();
  let release!: (value: unknown) => void;
  subject.api.me.mockImplementationOnce(
    () =>
      new Promise((r) => {
        release = r;
      }),
  );
  const reload = subject.runtime.prepareSavedPlacePolicyConsent(
    subject.runtime.getSavedPlacePrincipalEpoch(),
    'me',
  );
  await vi.waitFor(() => expect(release).toBeTypeOf('function'));
  subject.failSecureWrite = true;
  await subject.runtime.handleAppleRevocation();
  expect(subject.runtime.getSnapshot()).toEqual({
    phase: 'anonymous',
    notice: 'apple-revoked-storage',
  });
  release(ACCOUNT);
  await reload;
  expect(subject.runtime.getSnapshot()).toEqual({
    phase: 'anonymous',
    notice: 'apple-revoked-storage',
  });
  expect(subject.vault.snapshot().handoff?.provider).toBe('apple');
  subject.failSecureWrite = false;
  await subject.runtime.retry();
  expect(subject.vault.snapshot().handoff).toBeNull();
  expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  expect(subject.runtime.getProvider()).toBe('kakao');
});

describe('Apple review regressions preserve session and retry ownership', () => {
  async function coldFixture(provider: 'apple' | 'kakao' = 'apple') {
    const subject = await fixture(undefined, true);
    subject.secure.set(
      NATIVE_AUTH_VAULT_KEY,
      JSON.stringify({
        schemaVersion: '1',
        refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
        handoff: null,
      }),
    );
    subject.api.refresh.mockResolvedValue(SECOND_TOKENS);
    subject.api.me.mockResolvedValue({ ...ACCOUNT, provider });
    return subject;
  }
  function deferred<T>() {
    let resolve!: (value: T) => void;
    let reject!: (error: unknown) => void;
    const promise = new Promise<T>((accept, fail) => {
      resolve = accept;
      reject = fail;
    });
    return { promise, resolve, reject };
  }

  it.each(['before-vault', 'refresh', 'me'] as const)(
    'retains cold-start revocation received at %s until the Apple owner is known',
    async (stage) => {
      const subject = await coldFixture();
      const response = deferred<any>();
      const phases: string[] = [];
      subject.runtime.subscribe(() => phases.push(subject.runtime.getSnapshot().phase));
      const navigate = vi.fn();
      subject.runtime.setReturnHandler(navigate);
      if (stage === 'before-vault') await subject.runtime.handleAppleRevocation();
      else subject.api[stage].mockReturnValueOnce(response.promise);
      const boot = subject.runtime.boot();
      if (stage !== 'before-vault') {
        await vi.waitFor(() => expect(subject.api[stage]).toHaveBeenCalledOnce());
        await subject.runtime.handleAppleRevocation();
        response.resolve(
          stage === 'refresh'
            ? SECOND_TOKENS
            : { ...ACCOUNT, provider: 'apple', policyAcceptanceRequired: true },
        );
      }
      await boot;
      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'anonymous',
        notice: 'apple-revoked',
      });
      expect(subject.runtime.currentAccessToken()).toBeNull();
      expect(subject.vault.snapshot().refresh).toBeNull();
      expect(phases).not.toContain('authenticated');
      expect(phases).not.toContain('policy-required');
      expect(navigate).not.toHaveBeenCalled();
      expect(subject.api.withdraw).not.toHaveBeenCalled();
    },
  );
  it('drops a cold revocation for a Kakao owner and does not carry it into a later Apple login', async () => {
    const subject = await coldFixture('kakao');
    await subject.runtime.handleAppleRevocation();
    await subject.runtime.boot();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
    subject.api.exchangeTicket.mockResolvedValue(THIRD_TOKENS);
    await subject.runtime.startAppleLogin();
    expect(subject.runtime.currentAccessToken()).toBe(THIRD_TOKENS.accessToken);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it('retains a pending revocation across refresh failure and a cancelled new login', async () => {
    const subject = await coldFixture();
    subject.api.refresh.mockRejectedValue(new NativeAuthApiFailure('transport'));
    await subject.runtime.handleAppleRevocation();
    await subject.runtime.boot();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'refresh',
    });
    subject.apple.authenticate.mockResolvedValue({ kind: 'cancelled' });
    await subject.runtime.startAppleLogin();
    subject.api.refresh.mockResolvedValue(SECOND_TOKENS);
    await subject.runtime.retry();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'apple-revoked' });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });
  it('does not cancel a newer Apple attempt when the revoked ambient owner resolves', async () => {
    const subject = await coldFixture();
    subject.api.me.mockRejectedValue(new NativeAuthApiFailure('transport'));
    await subject.runtime.handleAppleRevocation();
    await subject.runtime.boot();
    const os = deferred<any>();
    subject.apple.authenticate.mockReturnValueOnce(os.promise);
    const login = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.apple.authenticate).toHaveBeenCalledOnce());
    subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
    subject.api.refresh.mockResolvedValue(THIRD_TOKENS);
    await subject.runtime.refresh();
    expect(subject.runtime.currentAccessToken()).toBeNull();
    os.resolve({
      kind: 'credential',
      state: 'A'.repeat(43),
      authorizationCode: 'synthetic-code',
      identityToken: 'e30.e30.c2ln',
    });
    await login;
    expect(subject.api.completeAppleLogin).toHaveBeenCalledOnce();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it.each(['replacement', 'clear-local'])(
    'does not apply an old revocation after %s',
    async (mode) => {
      const subject = await coldFixture();
      subject.api.me.mockRejectedValue(new NativeAuthApiFailure('transport'));
      await subject.runtime.handleAppleRevocation();
      await subject.runtime.boot();
      if (mode === 'clear-local') await subject.runtime.clearLocalSession();
      subject.api.me.mockResolvedValue({ ...ACCOUNT, provider: 'apple' });
      subject.api.exchangeTicket.mockResolvedValue(THIRD_TOKENS);
      await subject.runtime.startAppleLogin();
      expect(subject.runtime.currentAccessToken()).toBe(THIRD_TOKENS.accessToken);
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    },
  );
  it('keeps deferred revocation cleanup retryable when secure deletion fails', async () => {
    const subject = await coldFixture();
    await subject.runtime.handleAppleRevocation();
    subject.failSecureRemove = true;
    await subject.runtime.boot();
    expect(subject.runtime.getSnapshot()).toEqual({
      phase: 'anonymous',
      notice: 'apple-revoked-storage',
    });
    subject.failSecureRemove = false;
    await subject.runtime.retry();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'apple-revoked' });
    expect(subject.vault.snapshot().refresh).toBeNull();
  });
  it.each(['apple', 'kakao'] as const)(
    'resumes the independent %s refresh after retrying pre-vault Apple signup cleanup',
    async (provider) => {
      const subject = await coldFixture(provider);
      const record = JSON.parse(subject.secure.get(NATIVE_AUTH_VAULT_KEY)!);
      record.handoff = {
        verifier: 'A'.repeat(43),
        returnTarget: 'me',
        createdAt: '2026-08-15T07:30:00Z',
        provider: 'apple',
        signup: { ticket: SIGNUP_TICKET, expiresAt: '2026-08-15T07:40:00Z' },
      };
      subject.secure.set(NATIVE_AUTH_VAULT_KEY, JSON.stringify(record));
      await subject.runtime.handleAppleRevocation();
      subject.failSecureWrite = true;
      await subject.runtime.boot();
      expect(subject.runtime.getSnapshot()).toMatchObject({ notice: 'apple-revoked-storage' });
      subject.failSecureWrite = false;
      await subject.runtime.retry();
      expect(subject.vault.snapshot().handoff).toBeNull();
      expect(subject.runtime.getSnapshot().phase).toBe(
        provider === 'apple' ? 'anonymous' : 'authenticated',
      );
      expect(subject.runtime.currentAccessToken()).toBe(
        provider === 'apple' ? null : SECOND_TOKENS.accessToken,
      );
    },
  );

  it('rechecks readiness once on a valid foreground without blocking or replacing retry state', async () => {
    const subject = await fixture(undefined, true);
    await subject.runtime.boot();
    subject.api.completeAppleLogin.mockRejectedValueOnce(new NativeAuthApiFailure('transport'));
    await subject.runtime.startAppleLogin();
    const state = subject.runtime.getSnapshot();
    const record = subject.secure.get(NATIVE_AUTH_VAULT_KEY);
    subject.api.appleBootstrap.mockRejectedValueOnce(new NativeAuthApiFailure('transport'));
    await subject.runtime.prepareAppleLogin();
    const readiness = deferred<any>();
    subject.api.appleBootstrap.mockReturnValueOnce(readiness.promise);
    const before = subject.api.appleBootstrap.mock.calls.length;
    const stale = subject.runtime.invalidatePrincipalBindings();
    const lease = subject.runtime.invalidatePrincipalBindings();
    await subject.runtime.onForeground(stale);
    await subject.runtime.onForeground(Object.freeze({}) as never);
    expect(subject.api.appleBootstrap).toHaveBeenCalledTimes(before);
    await subject.runtime.onForeground(lease);
    await subject.runtime.onForeground(lease);
    const overlap = subject.runtime.prepareAppleLogin();
    expect(subject.api.appleBootstrap).toHaveBeenCalledTimes(before + 1);
    readiness.resolve({ ...BOOTSTRAP, provider: 'apple' });
    await overlap;
    expect(subject.runtime.getAppleAvailable()).toBe(true);
    expect(subject.runtime.getSnapshot()).toBe(state);
    expect(subject.secure.get(NATIVE_AUTH_VAULT_KEY)).toBe(record);
    await subject.runtime.retry();
    expect(subject.apple.authenticate).toHaveBeenCalledTimes(2);
  });
  it.each(['flag-off', 'unavailable'])(
    'foreground readiness does not start Apple authentication for %s',
    async (mode) => {
      const subject = await fixture(undefined, mode !== 'flag-off');
      subject.apple.isAvailable.mockResolvedValue(false);
      await subject.runtime.boot();
      await subject.runtime.onForeground(subject.runtime.invalidatePrincipalBindings());
      await subject.runtime.prepareAppleLogin();
      expect(subject.api.appleBootstrap).not.toHaveBeenCalled();
      expect(subject.apple.authenticate).not.toHaveBeenCalled();
      if (mode === 'flag-off') expect(subject.apple.isAvailable).not.toHaveBeenCalled();
    },
  );

  it.each(['none', 'apple', 'kakao'] as const)(
    'handles complete deletion-pending with %s ambient session',
    async (provider) => {
      const subject =
        provider === 'none' ? await fixture(undefined, true) : await coldFixture(provider);
      await subject.runtime.boot();
      const refresh = subject.vault.snapshot().refresh;
      subject.api.completeAppleLogin.mockRejectedValue(problem('AUTH_ACCOUNT_DELETION_PENDING'));
      await subject.runtime.startAppleLogin();
      expect(subject.runtime.getSnapshot()).toEqual(
        provider === 'none'
          ? { phase: 'deletion-pending', provider: 'apple' }
          : { phase: 'authenticated', policyAcceptanceRequired: false },
      );
      if (provider !== 'none') expect(subject.runtime.getProvider()).toBe(provider);
      expect(subject.vault.snapshot().refresh).toEqual(refresh);
      expect(subject.vault.snapshot().handoff).toBeNull();
      await subject.runtime.retry();
      expect(subject.api.completeAppleLogin).toHaveBeenCalledOnce();
    },
  );
  it('keeps ambient refresh retry when Apple complete returns deletion-pending', async () => {
    const subject = await coldFixture('kakao');
    await subject.runtime.boot();
    subject.api.completeAppleLogin.mockRejectedValue(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    subject.api.me.mockRejectedValue(problem('AUTH_ACCESS_INVALID'));
    subject.api.refresh.mockRejectedValue(new NativeAuthApiFailure('transport'));
    await subject.runtime.startAppleLogin();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'refresh',
    });
    expect(subject.vault.snapshot().refresh).not.toBeNull();
  });
  it('ignores a stale complete deletion-pending after a replacement Kakao session', async () => {
    const subject = await fixture(undefined, true);
    await subject.runtime.boot();
    const result = deferred<any>();
    subject.api.completeAppleLogin.mockReturnValueOnce(result.promise);
    const login = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.api.completeAppleLogin).toHaveBeenCalledOnce());
    await subject.runtime.clearLocalSession();
    await subject.runtime.startLogin();
    await subject.runtime.handleLink(membershipLink());
    result.reject(problem('AUTH_ACCOUNT_DELETION_PENDING'));
    await login;
    expect(subject.runtime.getProvider()).toBe('kakao');
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it('marks storage retry only when its captured operation restarts Apple authentication', async () => {
    const subject = await fixture(undefined, true);
    await subject.runtime.boot();
    subject.failSecureWrite = true;
    await subject.runtime.startAppleLogin();
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'storage-unavailable',
      retryAction: 'apple-login',
    });
    subject.failSecureWrite = false;
    await subject.runtime.retry();
    expect(subject.apple.authenticate).toHaveBeenCalledTimes(2);
  });
  it.each(['membership-ticket', 'signup-completion', 'policy-browser'])(
    'keeps the ordinary %s retry without new OS authentication',
    async (operation) => {
      const subject = await fixture(undefined, true);
      await subject.runtime.boot();
      if (operation !== 'membership-ticket')
        subject.api.completeAppleLogin.mockResolvedValue({
          schemaVersion: '1',
          kind: 'signup-policy-required',
          signupTicket: SIGNUP_TICKET,
          expiresAt: '2026-08-15T07:40:00Z',
          returnTarget: 'me',
        });
      const api =
        operation === 'membership-ticket' ? subject.api.exchangeTicket : subject.api.completeSignup;
      if (operation !== 'policy-browser')
        api.mockRejectedValue(new NativeAuthApiFailure('transport'));
      await subject.runtime.startAppleLogin();
      if (operation === 'signup-completion') await subject.runtime.completeSignup(true);
      if (operation === 'policy-browser') {
        vi.mocked(subject.browser.openPolicy).mockRejectedValueOnce(new Error('offline'));
        await subject.runtime.openPolicy('terms');
      }
      expect(subject.runtime.getSnapshot()).toMatchObject({ phase: 'retryable-error' });
      expect(subject.runtime.getSnapshot()).not.toHaveProperty('retryAction');
      api.mockResolvedValue(TOKENS);
      await subject.runtime.retry();
      expect(subject.apple.authenticate).toHaveBeenCalledOnce();
      if (operation === 'policy-browser')
        expect(subject.browser.openPolicy).toHaveBeenCalledTimes(2);
      else expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    },
  );

  async function unknownWithdrawal(provider: 'apple' | 'kakao' = 'apple') {
    const subject = await coldFixture(provider);
    await subject.runtime.boot();
    subject.api.withdraw.mockRejectedValue(new NativeAuthApiFailure('transport'));
    const confirmation = await subject.runtime.prepareWithdrawal();
    await subject.runtime.confirmWithdrawal(confirmation!);
    expect(subject.runtime.getSnapshot()).toMatchObject({
      phase: 'retryable-error',
      reason: 'withdrawal-result-unknown',
    });
    return subject;
  }
  it.each(['revoked', 'refresh-invalid'])(
    'retains conservative Apple unlink guidance after lost DELETE response and %s',
    async (mode) => {
      const subject = await unknownWithdrawal();
      subject.api.me.mockRejectedValue(
        problem(mode === 'revoked' ? 'AUTH_SESSION_REVOKED' : 'AUTH_ACCESS_INVALID'),
      );
      subject.api.refresh.mockRejectedValue(problem('AUTH_REFRESH_INVALID'));
      await subject.runtime.retry();
      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'anonymous',
        notice: 'apple-withdrawal-result-unknown',
      });
      expect(subject.runtime.currentAccessToken()).toBeNull();
      expect(subject.vault.snapshot().refresh).toBeNull();
      expect(subject.api.withdraw).toHaveBeenCalledOnce();
    },
  );
  it('preserves the existing Kakao unknown-withdrawal response', async () => {
    const subject = await unknownWithdrawal('kakao');
    subject.api.me.mockRejectedValue(problem('AUTH_ACCESS_INVALID'));
    subject.api.refresh.mockRejectedValue(problem('AUTH_REFRESH_INVALID'));
    await subject.runtime.retry();
    expect(subject.runtime.getSnapshot()).toEqual({ phase: 'anonymous', notice: 'deleted' });
  });
  it.each(['me', 'refresh'] as const)(
    'drops stale withdrawal guidance when a new login starts during %s',
    async (stage) => {
      const subject = await unknownWithdrawal();
      const result = deferred<any>();
      subject.api.me.mockRejectedValue(problem('AUTH_ACCESS_INVALID'));
      subject.api[stage].mockReturnValueOnce(result.promise);
      const before = subject.api[stage].mock.calls.length;
      const probe = subject.runtime.retry();
      await vi.waitFor(() => expect(subject.api[stage].mock.calls.length).toBeGreaterThan(before));
      await subject.runtime.startLogin();
      const state = subject.runtime.getSnapshot();
      const handoff = subject.vault.snapshot().handoff;
      result.reject(problem(stage === 'me' ? 'AUTH_SESSION_REVOKED' : 'AUTH_REFRESH_INVALID'));
      await probe;
      expect(subject.runtime.getSnapshot()).toEqual(state);
      expect(subject.vault.snapshot().handoff).toEqual(handoff);
      expect(subject.api.withdraw).toHaveBeenCalledOnce();
    },
  );
  it.each(['refresh', 'account'] as const)(
    'saves a successful withdrawal-probe rotation without overwriting a newer login during %s',
    async (stage) => {
      const subject = await unknownWithdrawal();
      const result = deferred<any>();
      subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCESS_INVALID'));
      if (stage === 'refresh') subject.api.refresh.mockReturnValueOnce(result.promise);
      else {
        subject.api.refresh.mockResolvedValueOnce(THIRD_TOKENS);
        subject.api.me.mockReturnValueOnce(result.promise);
      }
      const before = subject.api[stage === 'refresh' ? 'refresh' : 'me'].mock.calls.length;
      const probe = subject.runtime.retry();
      await vi.waitFor(() =>
        expect(subject.api[stage === 'refresh' ? 'refresh' : 'me'].mock.calls.length).toBe(
          before + (stage === 'refresh' ? 1 : 2),
        ),
      );
      await subject.runtime.startLogin();
      const state = subject.runtime.getSnapshot();
      result.resolve(stage === 'refresh' ? THIRD_TOKENS : { ...ACCOUNT, provider: 'apple' });
      await probe;
      expect(subject.vault.snapshot().refresh?.refreshToken).toBe(THIRD_TOKENS.refreshToken);
      expect(subject.runtime.currentAccessToken()).toBe(THIRD_TOKENS.accessToken);
      expect(subject.runtime.getSnapshot()).toEqual(state);
      expect(subject.vault.snapshot().handoff?.provider).not.toBe('apple');
      expect(subject.api.withdraw).toHaveBeenCalledOnce();
    },
  );

  it('does not replace a new login with an uncertain old DELETE response', async () => {
    const subject = await coldFixture();
    await subject.runtime.boot();
    const result = deferred<any>();
    subject.api.withdraw.mockReturnValueOnce(result.promise);
    const confirmation = await subject.runtime.prepareWithdrawal();
    const withdrawal = subject.runtime.confirmWithdrawal(confirmation!);
    await vi.waitFor(() => expect(subject.api.withdraw).toHaveBeenCalledOnce());
    await subject.runtime.startLogin();
    const state = subject.runtime.getSnapshot();
    result.reject(new NativeAuthApiFailure('transport'));
    await withdrawal;
    expect(subject.runtime.getSnapshot()).toEqual(state);
  });
  it.each(['apple', 'kakao'] as const)(
    'lets cancelled %s login own the shared withdrawal-probe refresh result',
    async (provider) => {
      for (const outcome of ['success', 'transport', 'invalid'] as const) {
        const subject = await unknownWithdrawal();
        subject.api.me.mockRejectedValueOnce(problem('AUTH_ACCESS_INVALID'));
        const response = deferred<any>();
        subject.api.refresh.mockReturnValueOnce(response.promise);
        const before = subject.api.refresh.mock.calls.length;
        const probe = subject.runtime.retry();
        await vi.waitFor(() => expect(subject.api.refresh).toHaveBeenCalledTimes(before + 1));
        subject.apple.authenticate.mockResolvedValue({ kind: 'cancelled' });
        vi.mocked(subject.browser.openAuthorization).mockResolvedValue('cancelled');
        const login =
          provider === 'apple' ? subject.runtime.startAppleLogin() : subject.runtime.startLogin();
        await vi.waitFor(() =>
          expect(
            provider === 'apple' ? subject.apple.authenticate : subject.browser.openAuthorization,
          ).toHaveBeenCalledOnce(),
        );
        // A cancelled Kakao attempt clears its selected durable handoff before joining refresh.
        await vi.waitFor(() => expect(subject.vault.snapshot().handoff).toBeNull());
        if (outcome === 'success') response.resolve(THIRD_TOKENS);
        else {
          const error =
            outcome === 'transport'
              ? new NativeAuthApiFailure('transport')
              : problem('AUTH_REFRESH_INVALID');
          subject.api.refresh.mockRejectedValue(error);
          response.reject(error);
        }
        await Promise.all([probe, login]);
        if (outcome === 'success') {
          expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
          expect(subject.vault.snapshot().refresh?.refreshToken).toBe(THIRD_TOKENS.refreshToken);
        } else if (outcome === 'transport') {
          expect(subject.runtime.getSnapshot()).toMatchObject({
            phase: 'retryable-error',
            reason: 'refresh',
            canRetry: true,
          });
          expect(subject.vault.snapshot().refresh).not.toBeNull();
        } else
          expect(subject.runtime.getSnapshot()).toEqual({
            phase: 'anonymous',
            notice: 'cancelled',
          });
        expect(subject.api.withdraw).toHaveBeenCalledOnce();
      }
    },
  );
  it('restores a cancelled login that joins just after the withdrawal probe account response', async () => {
    const subject = await unknownWithdrawal();
    const account = deferred<any>();
    const os = deferred<any>();
    subject.api.me
      .mockRejectedValueOnce(problem('AUTH_ACCESS_INVALID'))
      .mockReturnValueOnce(account.promise);
    subject.api.refresh.mockResolvedValueOnce(THIRD_TOKENS);
    const before = subject.api.me.mock.calls.length;
    const probe = subject.runtime.retry();
    await vi.waitFor(() => expect(subject.api.me).toHaveBeenCalledTimes(before + 2));
    subject.apple.authenticate.mockReturnValueOnce(os.promise);
    const login = subject.runtime.startAppleLogin();
    await vi.waitFor(() => expect(subject.apple.authenticate).toHaveBeenCalledOnce());
    account.resolve({ ...ACCOUNT, provider: 'apple' });
    os.resolve({ kind: 'cancelled' });
    await Promise.all([probe, login]);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    expect(subject.vault.snapshot().refresh?.refreshToken).toBe(THIRD_TOKENS.refreshToken);
  });
});

describe('Native production runtime image composition', () => {
  const ids = [imageTestId(1), imageTestId(2)];
  const success = { kind: 'success', response: imageTestValue(ids) };
  const authenticatedImages = async () => {
    const f = await fixture();
    await openLogin(f);
    await f.runtime.handleLink(membershipLink());
    return f;
  };
  it('uses the successor bearer after one existing session recovery', async () => {
    const f = await authenticatedImages();
    f.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    f.placeImagesRequester.request
      .mockResolvedValueOnce({
        kind: 'auth-problem',
        problem: problem('AUTH_ACCESS_EXPIRED').problem,
      })
      .mockResolvedValueOnce(success);
    const signal = new AbortController().signal;
    expect(await f.runtime.requestSavedPlaceImages(ids, signal)).toEqual(success);
    expect(f.api.refresh).toHaveBeenCalledOnce();
    expect(f.placeImagesRequester.request.mock.calls).toEqual([
      [TOKENS.accessToken, ids, signal],
      [SECOND_TOKENS.accessToken, ids, signal],
    ]);
  });
  it('does not convert image availability into a global auth error', async () => {
    const f = await authenticatedImages();
    f.placeImagesRequester.request.mockResolvedValue({ kind: 'unavailable' });
    expect(await f.runtime.requestSavedPlaceImages(ids, new AbortController().signal)).toEqual({
      kind: 'unavailable',
    });
    expect(f.runtime.getSnapshot().phase).toBe('authenticated');
    expect(f.api.refresh).not.toHaveBeenCalled();
  });
  it('drops a late response after owner cleanup', async () => {
    const f = await authenticatedImages();
    let resolve!: (value: unknown) => void;
    f.placeImagesRequester.request.mockImplementation(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const pending = f.runtime.requestSavedPlaceImages(ids, new AbortController().signal);
    await f.runtime.logout('current');
    resolve(success);
    expect(await pending).toEqual({ kind: 'unavailable' });
  });
  it('does not request for an aborted caller or anonymous session', async () => {
    const f = await fixture();
    await f.runtime.boot();
    expect(await f.runtime.requestSavedPlaceImages(ids, new AbortController().signal)).toEqual({
      kind: 'unavailable',
    });
    expect(f.placeImagesRequester.request).not.toHaveBeenCalled();
    const a = await authenticatedImages(),
      controller = new AbortController();
    controller.abort();
    expect(await a.runtime.requestSavedPlaceImages(ids, controller.signal)).toEqual({
      kind: 'unavailable',
    });
    expect(a.placeImagesRequester.request).not.toHaveBeenCalled();
  });
});

import neutralLibraryWire from '../../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json';
import {AuthenticatedNativeSavedPlaceLibraryRequester} from './saved-place-library-list-request';
describe('Naver retained projection epoch through the real Auth/requester/fetch boundary', () => {
  it('binds an Archive venue request to the observed epoch and drops late support after logout', async () => {
    const subject = await fixture(undefined, false, 'NAVER_V1');
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    subject.savedPlaceLibraryRequester.requestList.mockResolvedValueOnce({kind: 'success', value: neutralLibraryWire});
    await subject.runtime.requestSavedPlaceLibrary({}, false, new AbortController().signal);
    expect(subject.runtime.getPlaceDataEpoch()).toBe(neutralLibraryWire.dataEpoch);

    let finish!: (value: unknown) => void;
    subject.savedPlaceLibraryRequester.requestList.mockImplementationOnce(() => new Promise(resolve => {finish = resolve;}));
    const signal = new AbortController().signal;
    const active = subject.runtime.requestSavedPlaceLibrary({category: 'HOTEL'}, false, signal);
    await vi.waitFor(() => expect(finish).toBeTypeOf('function'));
    expect(subject.savedPlaceLibraryRequester.requestList).toHaveBeenLastCalledWith(
      expect.any(String), {category: 'HOTEL'}, signal, neutralLibraryWire.dataEpoch,
    );
    await subject.runtime.logout('current');
    finish({kind: 'success', value: {...neutralLibraryWire, venueFilters: true}});
    await expect(active).resolves.toMatchObject({kind: 'transport'});
    expect(subject.runtime.getPlaceDataEpoch()).toBeNull();
  });

  it('purges private projections on rights failure, drops a late prior read and preserves auth/navigation/economics', async () => {
    let finishHome!: (value: Response) => void;
    const homeFetch = vi.fn<typeof fetch>().mockImplementation(async () => new Promise(resolve => {finishHome = resolve;}));
    const actualHomeRequester = new (await import('./my-home-request')).NativeMyHomeRequester({apiOrigin: 'https://api.pinpop.example', fetch: homeFetch as typeof fetch, placeProfile: 'NAVER_V1'});
    const subject = await fixture(undefined, false, 'NAVER_V1', {myHomeRequester: actualHomeRequester}); await openLogin(subject); await subject.runtime.handleLink(membershipLink());
    const response = (value: unknown, status = 200) => {const body = JSON.stringify(value); return new Response(body, {status, headers: {
      'Content-Type': status === 200 ? 'application/json' : 'application/problem+json', 'Content-Length': String(new TextEncoder().encode(body).length),
      'Cache-Control': 'private, no-store, max-age=0', 'Pragma': 'no-cache', 'X-Content-Type-Options': 'nosniff'}});};
    let late: ((value: Response) => void) | null = null;
    const transport = vi.fn<typeof fetch>().mockResolvedValueOnce(response(neutralLibraryWire)).mockImplementationOnce(async () => new Promise(resolve => {late = resolve;}))
      .mockResolvedValueOnce(response({type: 'https://pinpop.example/problems/saved-place-library', title: 'Saved place library request failed', status: 503, code: 'PLACE_CAPABILITY_UNAVAILABLE', retryable: false}, 503));
    const requester = new AuthenticatedNativeSavedPlaceLibraryRequester({apiOrigin: 'https://api.pinpop.example', fetch: transport as typeof fetch, placeProfile: 'NAVER_V1'});
    subject.savedPlaceLibraryRequester.requestList.mockImplementation(requester.requestList.bind(requester));
    subject.savedPlaceLibraryRequester.requestRecentVisits.mockImplementation(requester.requestRecentVisits.bind(requester));
    const before = {private: subject.runtime.getSavedPlacePrincipalEpoch(), interaction: subject.runtime.getPlaceInteractionEpoch(), navigation: subject.runtime.getNotificationPrincipalEpoch(), home: subject.runtime.getNotificationPrincipalEpoch()};
    const first = await subject.runtime.requestSavedPlaceLibrary({limit: 20}, false, new AbortController().signal);
    expect(first.kind).toBe('success'); expect(subject.runtime.getPlaceDataEpoch()).toBe(neutralLibraryWire.dataEpoch);
    const homePending = subject.runtime.requestMyHome({method: 'GET', path: ''}, new AbortController().signal);
    await vi.waitFor(() => expect(homeFetch).toHaveBeenCalledOnce());
    const pending = subject.runtime.requestSavedPlaceLibrary({limit: 20}, false, new AbortController().signal);
    await vi.waitFor(() => expect(late).not.toBeNull());
    const denied = await subject.runtime.requestSavedPlaceRecentVisits(new AbortController().signal);
    expect(denied.kind).toBe('problem'); expect(subject.runtime.getPlaceDataEpoch()).toBeNull(); expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBeGreaterThan(before.private); expect(subject.runtime.getPlaceInteractionEpoch()).toBeGreaterThan(before.interaction);
    expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(before.navigation); expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(before.home); expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    finishHome(response({wallet: 'untouched'})); expect((await homePending).kind).toBe('response');
    expect(new Headers(homeFetch.mock.calls[0]?.[1]?.headers).get('X-PinPop-Place-Contract')).toBeNull();
    late!(response(neutralLibraryWire)); expect((await pending).kind).toBe('transport'); expect(subject.runtime.getPlaceDataEpoch()).toBeNull();
    for (const [url, init] of transport.mock.calls) {expect(String(url)).not.toContain('/api/v3/saved-place-library'); expect(new Headers(init?.headers).get('X-PinPop-Place-Contract')).toBe('neutral-v2');}
    expect(subject.api.refresh).not.toHaveBeenCalled(); expect(subject.api.logout).not.toHaveBeenCalled();
  });
});

it('keeps actual Naver v3 readers when local producers are disabled and performs zero create/retry HTTP', async () => {
  const {NativeExtractionJobRequester} = await import('../extraction-jobs/extraction-job-request');
  const value = {schemaVersion: 'extraction-job-list.v3', profile: 'NAVER_V1', dataEpoch: '10000000-0000-4000-8000-000000000001', items: [], nextCursor: null};
  const fetcher = vi.fn<typeof fetch>().mockResolvedValue(new Response(JSON.stringify(value), {headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-08-15T07:30:00Z'}}));
  const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  const subject = await fixture(undefined, false, 'NAVER_V1', {extractionJobRequester: requester, placeProducersEnabled: false});
  await openLogin(subject); await subject.runtime.handleLink(membershipLink());
  const input = {url: 'https://www.instagram.com/p/ABCDE/', clientRequestId: '20000000-0000-4000-8000-000000000001', deviceRegistrationId: null};
  const signal = new AbortController().signal;
  expect(await subject.runtime.createExtractionJob(input, signal)).toEqual({kind: 'producer-disabled'});
  expect(await subject.runtime.retryExtractionJob(input.clientRequestId, input, signal)).toEqual({kind: 'producer-disabled'});
  expect(fetcher).not.toHaveBeenCalled();
  expect(await subject.runtime.requestExtractionJobs({}, signal)).toMatchObject({kind: 'success', value});
  expect(String(fetcher.mock.calls[0]?.[0])).toBe('https://api.pinpop.example/api/v3/extraction-jobs');
  expect(fetcher).toHaveBeenCalledOnce(); expect(subject.runtime.getPlaceProfile()).toBe('NAVER_V1');
  expect(new Headers(fetcher.mock.calls[0]?.[1]?.headers).get('X-PinPop-Extraction-Completion')).toBe('hybrid-v1');
});


describe('Native Naver direct publication ownership',()=>{
  it('drops pre-suppression detail/library/images and accepts fresh private library data without a new search',async()=>{
    const subject=await fixture(undefined,false,'NAVER_V1',{naverDirectEnrichmentEnabled:true});
    await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    const runtime=subject.runtime, signal=new AbortController().signal, path=`/api/v2/saved-place-cards/${naverCardId}`;
    const detail=()=>runtime.requestSavedPlaceCardDetail(path,naverCardId,signal,DETAIL_OWNER);
    subject.savedPlaceDetailRequester.request.mockResolvedValue(naverDetailResult());
    expect(await detail()).toHaveProperty('naverDirect.enrichment.status','READY');
    const context=runtime.getPlaceProjectionContext();
    let finishDetail!: (v:unknown)=>void, finishList!: (v:unknown)=>void, finishImages!: (v:unknown)=>void;
    subject.savedPlaceDetailRequester.request.mockImplementationOnce(()=>new Promise(resolve=>{finishDetail=resolve;}));
    subject.savedPlaceLibraryRequester.requestList.mockImplementationOnce(()=>new Promise(resolve=>{finishList=resolve;}));
    subject.placeImagesRequester.request.mockImplementationOnce(()=>new Promise(resolve=>{finishImages=resolve;}));
    const oldDetail=detail(), oldList=runtime.requestSavedPlaceLibrary({},false,signal), oldImages=runtime.requestSavedPlaceImages([naverCardId],signal);
    const hidden=naverDetailResult();subject.savedPlaceDetailRequester.request.mockResolvedValueOnce({...hidden,naverDirect:{...hidden.naverDirect,enrichment:null,freshness:null}});
    expect(await detail()).toHaveProperty('naverDirect.enrichment',null);
    const imageBody={...imageTestValue([naverCardId],'SKIPPED',0),schemaVersion:'pinpop-place-images.v2',dataEpoch:naverEpoch};
    subject.placeImagesRequester.request.mockResolvedValueOnce({kind:'success',response:imageBody});await runtime.requestSavedPlaceImages([naverCardId],signal);
    const library=naverLibrary();library.items=library.items.slice(0,1);library.items[0]!.displayKeywords=['old-derived'];library.items[0]!.keywordCount=1;
    finishDetail(naverDetailResult()); finishList({kind:'success',value:library});finishImages({kind:'success',response:{...imageBody,items:imageTestValue([naverCardId]).items}});
    expect(await oldDetail).toHaveProperty('naverDirect.enrichment',null);
    expect(await oldList).toMatchObject({kind:'success',value:{items:[{displayKeywords:[]}]}});
    expect(await oldImages).toMatchObject({kind:'success',response:{items:[{images:[]}]}});
    library.items[0]!.displayKeywords=['private-source'];subject.savedPlaceLibraryRequester.requestList.mockResolvedValueOnce({kind:'success',value:library});
    expect(await runtime.requestSavedPlaceLibrary({},false,signal)).toMatchObject({kind:'success',value:{items:[{displayKeywords:['private-source']}]}});
    expect(runtime.getPlaceProjectionContext()).toBe(context);expect(subject.api.refresh).not.toHaveBeenCalled();
  });
  it('does not send image requests when NAVER direct opt-in is off',async()=>{
    const subject=await fixture(undefined,false,'NAVER_V1');await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    expect(await subject.runtime.requestSavedPlaceImages([naverCardId],new AbortController().signal)).toEqual({kind:'unavailable'});
    expect(subject.placeImagesRequester.request).not.toHaveBeenCalled();
  });
  it('image rights problems invalidate place data without authentication refresh/logout',async()=>{
    const subject=await fixture(undefined,false,'NAVER_V1',{naverDirectEnrichmentEnabled:true});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    const context=subject.runtime.getPlaceProjectionContext();
    subject.placeImagesRequester.request.mockResolvedValueOnce({kind:'place-problem',problem:{code:'PLACE_DATA_RIGHTS_UNAVAILABLE'}});
    expect(await subject.runtime.requestSavedPlaceImages([naverCardId],new AbortController().signal)).toEqual({kind:'unavailable'});
    expect(subject.runtime.getPlaceProjectionContext()).not.toBe(context);expect(subject.api.refresh).not.toHaveBeenCalled();expect(subject.api.logout).not.toHaveBeenCalled();
  });
});

it.each(['CREATED','ALREADY_SAVED'])('invalidates shared metadata before returning a %s map or batch save and leaves unknown unsettled',async outcome=>{
 const map={save:vi.fn(async()=>({kind:'success',value:{cardId:naverCardId,outcome}})),batchSave:vi.fn(async()=>({kind:'success',value:{items:[{cardId:naverCardId,outcome}]}}))};
 const subject=await fixture(undefined,false,'NAVER_V1',{sharedEnrichmentRequester:{} as never,mapSearchVisitRequester:map as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
 const signal=new AbortController().signal;subject.savedPlaceDetailRequester.request.mockResolvedValue(naverDetailResult());await subject.runtime.requestSavedPlaceCardDetail(`/api/v2/saved-place-cards/${naverCardId}`,naverCardId,signal,DETAIL_OWNER);
 const shared=subject.runtime.sharedEnrichment!;const invalidated=vi.spyOn(shared,'invalidate');
 await subject.runtime.requestMapPlaceSave({} as never,'synthetic-save',signal);expect(invalidated).toHaveBeenLastCalledWith([naverCardId]);
 await subject.runtime.saveNeutralPlaceCards({} as never,signal);expect(invalidated).toHaveBeenCalledTimes(2);
 map.save.mockResolvedValueOnce({kind:'transport'} as never);await subject.runtime.requestMapPlaceSave({} as never,'unknown-save',signal);expect(invalidated).toHaveBeenCalledTimes(2);shared.setScope(null);
});


describe('support owner lineage through real Native Auth runtime',()=>{
  const request={kind:'create-ticket' as const,body:'{"schemaVersion":1,"category":"BUG","title":"제목","body":"비공개 문의","diagnostics":null}',key:'support-v1.1786779000000.abcdef00-0000-4000-8000-000000000001'};
  it('public announcements do not recover Auth or attach a session even while anonymous',async()=>{
    const wire={request:vi.fn(async()=>({kind:'response',status:200,body:{schemaVersion:1,items:[],nextCursor:null},retryAfterSeconds:null}))};
    const subject=await fixture(undefined,false,undefined,{supportRequester:wire as never});await subject.runtime.boot();const before=subject.api.bootstrap.mock.calls.length;
    await subject.runtime.requestCommunication({kind:'announcements'},new AbortController().signal,subject.runtime.getNotificationPrincipalEpoch());
    expect((wire.request.mock.calls[0] as unknown as [unknown])[0]).toBeNull();expect(subject.api.bootstrap).toHaveBeenCalledTimes(before);expect(subject.api.me).not.toHaveBeenCalled();expect(subject.api.refresh).not.toHaveBeenCalled();
  });
  it('allows one same-owner 401 recovery with the original body/key and no provider projection header',async()=>{
    const wire={request:vi.fn().mockResolvedValueOnce({kind:'auth',problem:problem('AUTH_ACCESS_EXPIRED').problem,retryNotBeforeEpochMs:null}).mockResolvedValue({kind:'response',status:201,body:{schemaVersion:1},retryAfterSeconds:null})};
    const subject=await fixture(undefined,false,undefined,{supportRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const owner=subject.runtime.getNotificationPrincipalEpoch();await subject.runtime.requestCommunication(request,new AbortController().signal,owner);
    expect(wire.request).toHaveBeenCalledTimes(2);expect(wire.request.mock.calls.map(c=>c[1])).toEqual([request,request]);expect(wire.request.mock.calls.map(c=>c[0])).toEqual([TOKENS.accessToken,SECOND_TOKENS.accessToken]);expect(subject.api.refresh).toHaveBeenCalledOnce();expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(owner);
    expect([...subject.secure.values()].join('')).not.toContain('비공개 문의');expect([...subject.secure.values()].join('')).not.toContain(request.key);
  });
  it('does not refresh or retry an uncertain transport outcome',async()=>{
    const wire={request:vi.fn(async()=>({kind:'transport',outcomeUnknown:true}))};const subject=await fixture(undefined,false,undefined,{supportRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    const result=await subject.runtime.requestCommunication(request,new AbortController().signal,subject.runtime.getNotificationPrincipalEpoch());expect(result).toEqual({kind:'transport',outcomeUnknown:true});expect(wire.request).toHaveBeenCalledOnce();expect(subject.api.refresh).not.toHaveBeenCalled();
  });
  it('discards an old owner completion and never sends its pending body under a replacement session',async()=>{
    let resolve!:(value:unknown)=>void;const wire={request:vi.fn(()=>new Promise(resolveValue=>{resolve=resolveValue;}))};const subject=await fixture(undefined,false,undefined,{supportRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    const owner=subject.runtime.getNotificationPrincipalEpoch(),pending=subject.runtime.requestCommunication(request,new AbortController().signal,owner);
    await subject.runtime.logout('current');await subject.runtime.startLogin('me');await subject.runtime.handleLink(membershipLink());expect(subject.runtime.getNotificationPrincipalEpoch()).not.toBe(owner);
    resolve({kind:'response',status:201,body:{schemaVersion:1},retryAfterSeconds:null});expect(await pending).toEqual({kind:'auth-required'});expect(await subject.runtime.requestCommunication(request,new AbortController().signal,owner)).toEqual({kind:'auth-required'});expect(wire.request).toHaveBeenCalledOnce();
  });
});

describe('community owner lineage through real Native Auth runtime',()=>{
  const write={method:'POST' as const,path:'/posts' as const,body:'{"requestId":"0f8fad5b-d9cb-469f-a165-70867728950e"}'};
  const ok={kind:'response' as const,status:201,bytes:new Uint8Array([123,125])};
  it('replays one same-owner 401 with the same body and fences the owner epoch',async()=>{
    const wire={request:vi.fn().mockResolvedValueOnce({kind:'auth',problem:problem('AUTH_ACCESS_EXPIRED').problem,retryNotBeforeEpochMs:null}).mockResolvedValue(ok)};
    const subject=await fixture(undefined,false,undefined,{communityRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.requestCommunity(write,new AbortController().signal,owner)).toEqual(ok);
    expect(wire.request.mock.calls.map(c=>[c[0],c[1]])).toEqual([[TOKENS.accessToken,write],[SECOND_TOKENS.accessToken,write]]);
    expect(await subject.runtime.requestCommunity(write,new AbortController().signal,owner+1)).toEqual({kind:'auth-required'});expect(wire.request).toHaveBeenCalledTimes(2);
  });
  it('treats a replayed access denial from a server without community routes as unsupported after one recovery',async()=>{
    const denial={kind:'auth',problem:problem('AUTH_ACCESS_MISSING').problem,retryNotBeforeEpochMs:null};
    const wire={request:vi.fn().mockResolvedValue(denial)};
    const subject=await fixture(undefined,false,undefined,{communityRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.requestCommunity({method:'GET',path:'/best'},new AbortController().signal,owner)).toEqual({kind:'unsupported'});
    expect(wire.request).toHaveBeenCalledTimes(2);expect(subject.api.refresh).toHaveBeenCalledOnce();expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(owner);
  });
  it('reports an unknown write outcome without retrying and drops an old owner completion',async()=>{
    const wire={request:vi.fn(async()=>({kind:'transport'}))};const subject=await fixture(undefined,false,undefined,{communityRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    expect(await subject.runtime.requestCommunity(write,new AbortController().signal,subject.runtime.getNotificationPrincipalEpoch())).toEqual({kind:'transport',outcomeUnknown:true});
    expect(await subject.runtime.requestCommunity({method:'GET',path:'/best'},new AbortController().signal,subject.runtime.getNotificationPrincipalEpoch())).toEqual({kind:'transport',outcomeUnknown:false});
    expect(wire.request).toHaveBeenCalledTimes(2);expect(subject.api.refresh).not.toHaveBeenCalled();
    let resolve!:(value:unknown)=>void;wire.request.mockImplementationOnce(()=>new Promise(r=>{resolve=r;}) as never);
    const owner=subject.runtime.getNotificationPrincipalEpoch(),pending=subject.runtime.requestCommunity(write,new AbortController().signal,owner);
    await subject.runtime.logout('current');await subject.runtime.startLogin('me');await subject.runtime.handleLink(membershipLink());
    resolve(ok);expect(await pending).toEqual({kind:'auth-required'});
  });
});

describe('pet owner lineage through real Native Auth runtime (squirrel-pet-ai-questions R10)',()=>{
  const ask={method:'POST' as const,path:'/api/v1/pet/interpretations' as const,body:'{"requestId":"0f8fad5b-d9cb-469f-a165-70867728950e","text":"북카페"}'};
  const quota={method:'GET' as const,path:'/api/v1/pet/quota' as const};
  const ok={kind:'response' as const,status:200,bytes:new Uint8Array([123,125])};
  const login=async(wire:unknown)=>{const subject=await fixture(undefined,false,undefined,{petRequester:wire as never});await openLogin(subject);await subject.runtime.handleLink(membershipLink());return subject;};
  it('replays one same-owner 401 with the identical POST and fences the owner epoch',async()=>{
    const wire={request:vi.fn().mockResolvedValueOnce({kind:'auth',problem:problem('AUTH_ACCESS_EXPIRED').problem,retryNotBeforeEpochMs:null}).mockResolvedValue(ok)};
    const subject=await login(wire);subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.requestPet(ask,new AbortController().signal,owner)).toEqual(ok);
    expect(wire.request.mock.calls.map(c=>[c[0],c[1]])).toEqual([[TOKENS.accessToken,ask],[SECOND_TOKENS.accessToken,ask]]);
    expect(await subject.runtime.requestPet(ask,new AbortController().signal,owner+1)).toEqual({kind:'auth-required'});expect(wire.request).toHaveBeenCalledTimes(2);
  });
  it('retries a quota transport failure once and never retries a question',async()=>{
    const wire={request:vi.fn(async()=>({kind:'transport'}))};const subject=await login(wire);const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.requestPet(ask,new AbortController().signal,owner)).toEqual({kind:'transport',outcomeUnknown:true});
    expect(wire.request).toHaveBeenCalledTimes(1);
    expect(await subject.runtime.requestPet(quota,new AbortController().signal,owner)).toEqual({kind:'transport',outcomeUnknown:false});
    expect(wire.request).toHaveBeenCalledTimes(3);
    wire.request.mockResolvedValueOnce({kind:'transport'} as never).mockResolvedValueOnce(ok as never);
    expect(await subject.runtime.requestPet(quota,new AbortController().signal,owner)).toEqual(ok);
    expect(wire.request).toHaveBeenCalledTimes(5);expect(subject.api.refresh).not.toHaveBeenCalled();
  });
  it('sends a question at most twice even when every replay is refused again',async()=>{
    const expired={kind:'auth',problem:problem('AUTH_ACCESS_EXPIRED').problem,retryNotBeforeEpochMs:null};
    const wire={request:vi.fn().mockResolvedValue(expired)};const subject=await login(wire);subject.api.refresh.mockResolvedValue(SECOND_TOKENS);
    await subject.runtime.requestPet(ask,new AbortController().signal,subject.runtime.getNotificationPrincipalEpoch());
    expect(wire.request.mock.calls.length).toBeLessThanOrEqual(2);
  });
  it('drops an old owner completion after logout and a new login',async()=>{
    const wire={request:vi.fn()};const subject=await login(wire);
    let resolve!:(value:unknown)=>void;wire.request.mockImplementationOnce(()=>new Promise(r=>{resolve=r;}));
    const owner=subject.runtime.getNotificationPrincipalEpoch(),pending=subject.runtime.requestPet(ask,new AbortController().signal,owner);
    await subject.runtime.logout('current');await subject.runtime.startLogin('me');await subject.runtime.handleLink(membershipLink());
    resolve(ok);expect(await pending).toEqual({kind:'auth-required'});
  });
  it('sends nothing without a requester or after the caller aborted',async()=>{
    const subject=await login(undefined);const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.requestPet(ask,new AbortController().signal,owner)).toEqual({kind:'transport',outcomeUnknown:false});
    const wire={request:vi.fn()};const other=await login(wire);const abort=new AbortController();abort.abort();
    expect(await other.runtime.requestPet(ask,abort.signal,other.runtime.getNotificationPrincipalEpoch())).toEqual({kind:'transport',outcomeUnknown:false});
    expect(wire.request).not.toHaveBeenCalled();
  });
});

describe('signed-in privacy policy link (pet-ai-gemini-notice R4)',()=>{
  const login=async()=>{
    const subject=await fixture(undefined,false,undefined,{});await openLogin(subject);await subject.runtime.handleLink(membershipLink());
    subject.api.bootstrap.mockClear();vi.mocked(subject.browser.openPolicy).mockClear();return subject;
  };
  const watch=(subject:Awaited<ReturnType<typeof login>>)=>{const seen:string[]=[];subject.runtime.subscribe(()=>seen.push(subject.runtime.getSnapshot().phase));return seen;};
  it('reads the public bootstrap once and opens the exact privacy URL without publishing, even when the channel is not ready',async()=>{
    const subject=await login();const seen=watch(subject);const owner=subject.runtime.getNotificationPrincipalEpoch();
    subject.api.bootstrap.mockResolvedValueOnce({...BOOTSTRAP,channelReady:false});
    expect(await subject.runtime.openCurrentPrivacyPolicy(owner)).toBe('opened');
    expect(subject.api.bootstrap).toHaveBeenCalledTimes(1);
    expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1);
    expect(subject.browser.openPolicy).toHaveBeenCalledWith('https://pinpop.example/legal/privacy/2026-08-01');
    expect(seen).toEqual([]);expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it.each([
    ['a disabled bootstrap',()=>Promise.resolve({schemaVersion:'1',provider:'kakao',enabled:false,policy:null,channelReady:false})],
    ['a policy path mismatch',()=>Promise.resolve({...BOOTSTRAP,policy:{...BOOTSTRAP.policy,privacyPath:'/legal/privacy/2026-09-01'}})],
    ['a transport failure',()=>Promise.reject(new Error('offline'))],
  ])('reports unavailable without publishing on %s',async(_,next)=>{
    const subject=await login();const seen=watch(subject);subject.api.bootstrap.mockImplementationOnce(next);
    expect(await subject.runtime.openCurrentPrivacyPolicy(subject.runtime.getNotificationPrincipalEpoch())).toBe('unavailable');
    expect(subject.browser.openPolicy).not.toHaveBeenCalled();expect(seen).toEqual([]);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it('reports a browser failure as unavailable without publishing',async()=>{
    const subject=await login();const seen=watch(subject);vi.mocked(subject.browser.openPolicy).mockRejectedValueOnce(new Error('no browser'));
    expect(await subject.runtime.openCurrentPrivacyPolicy(subject.runtime.getNotificationPrincipalEpoch())).toBe('unavailable');
    expect(seen).toEqual([]);expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });
  it('opens nothing for another owner, after the owner changes mid-read, or outside the signed-in phase',async()=>{
    const subject=await login();const owner=subject.runtime.getNotificationPrincipalEpoch();
    expect(await subject.runtime.openCurrentPrivacyPolicy(owner+1)).toBe('unavailable');expect(subject.api.bootstrap).not.toHaveBeenCalled();
    let resolve!:(value:typeof BOOTSTRAP)=>void;subject.api.bootstrap.mockImplementationOnce(()=>new Promise(r=>{resolve=r;}));
    const pending=subject.runtime.openCurrentPrivacyPolicy(owner);
    await subject.runtime.logout('current');resolve(BOOTSTRAP);
    expect(await pending).toBe('unavailable');
    expect(await subject.runtime.openCurrentPrivacyPolicy(subject.runtime.getNotificationPrincipalEpoch())).toBe('unavailable');
    expect(subject.browser.openPolicy).not.toHaveBeenCalled();
  });
  it('merges a double tap into one bootstrap read and one browser open',async()=>{
    const subject=await login();const owner=subject.runtime.getNotificationPrincipalEpoch();
    const [first,second]=await Promise.all([subject.runtime.openCurrentPrivacyPolicy(owner),subject.runtime.openCurrentPrivacyPolicy(owner)]);
    expect([first,second]).toEqual(['opened','opened']);
    expect(subject.api.bootstrap).toHaveBeenCalledTimes(1);expect(subject.browser.openPolicy).toHaveBeenCalledTimes(1);
  });
});

describe('Native recommendation Auth ownership', () => {
  const input = { scope: 'MY_PLACES', query: '조용한 하루', region: '', category: 'ALL' } as const;
  const empty = { status: 'EMPTY', scope: 'MY_PLACES', mode: 'COURSE', items: [] };
  const json = (value: unknown, status = 200, headers = {}) => new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json', ...headers } });
  const setup = async (transport: (...args: Parameters<typeof fetch>) => Promise<Response>) => {
    const subject = await fixture(undefined, false, undefined, { recommendationRequester: new AuthenticatedNativeRecommendationRequester({ apiOrigin: 'https://api.pinpop.test', fetch: transport as typeof fetch }) });
    await openLogin(subject);
    await subject.runtime.handleLink(membershipLink());
    return subject;
  };

  it('recovers a definitive expired credential once, with the identical input and new token', async () => {
    const transport = vi.fn<typeof fetch>(async (_url, init) => new Headers(init?.headers).get('Authorization') === 'Bearer ' + TOKENS.accessToken
      ? json(problem('AUTH_ACCESS_EXPIRED').problem, 401, { 'Content-Type': 'application/problem+json', 'Cache-Control': 'no-store' }) : json(empty));
    const subject = await setup(transport);
    subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    expect(await subject.runtime.requestRecommendation(input, new AbortController().signal)).toEqual({ kind: 'success', value: empty });
    expect(transport).toHaveBeenCalledTimes(2);
    expect(transport.mock.calls[0]![1]!.body).toBe(transport.mock.calls[1]![1]!.body);
    expect(subject.api.refresh).toHaveBeenCalledOnce();
  });

  it.each([429, 503, 401])('does not refresh credentials or replay an ordinary upstream HTTP %s JSON failure', async status => {
    const transport = vi.fn<typeof fetch>(async () => json({ code: status === 429 ? 'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED' : 'RECOMMENDATION_UNAVAILABLE', retryable: true }, status));
    const subject = await setup(transport);
    expect((await subject.runtime.requestRecommendation(input, new AbortController().signal)).kind).toBe(status === 429 ? 'limited' : status === 503 ? 'unavailable' : 'transport');
    expect(subject.api.refresh).not.toHaveBeenCalled();
    expect(transport).toHaveBeenCalledOnce();
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
  });

  it.each(['background', 'logout', 'new-request', 'caller-abort'] as const)('cancels and discards a late private result after %s', async event => {
    let resolve!: (value: Response) => void;
    const transport = vi.fn<typeof fetch>().mockImplementationOnce(() => new Promise(done => { resolve = done; })).mockImplementation(async () => json(empty));
    const subject = await setup(transport);
    const caller = new AbortController();
    const first = subject.runtime.requestRecommendation(input, caller.signal);
    if (event === 'background') subject.runtime.invalidatePrincipalBindings();
    if (event === 'logout') await subject.runtime.logout('current');
    if (event === 'caller-abort') caller.abort();
    if (event === 'new-request') expect((await subject.runtime.requestRecommendation(input, new AbortController().signal)).kind).toBe('success');
    resolve(json(empty));
    expect(await first).toEqual({ kind: 'transport', reason: 'aborted' });
    expect(transport.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    expect(transport).toHaveBeenCalledTimes(event === 'new-request' ? 2 : 1);
  });

  it.each(['AUTH_RATE_LIMITED', 'AUTH_PROVIDER_UNAVAILABLE', 'AUTH_INTERNAL_RETRYABLE', 'AUTH_POLICY_ACCEPTANCE_REQUIRED'] as const)(
    'does not replay late %s after another operation installed a successor credential', async code => {
      let complete!: (value: Response) => void;
      const transport = vi.fn<typeof fetch>(() => new Promise(resolve => { complete = resolve; }));
      const subject = await setup(transport);
      const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
      const pending = subject.runtime.requestRecommendation(input, new AbortController().signal);
      subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
      expect(await subject.runtime.refreshSavedPlaceSession(epoch)).toBe('completed');
      const denied = problem(code).problem!;
      complete(json(denied, denied.status, { 'Content-Type': 'application/problem+json', 'Cache-Control': 'no-store' }));
      expect((await pending).kind).toBe('auth');
      expect(transport).toHaveBeenCalledOnce();
      expect(subject.api.refresh).toHaveBeenCalledOnce();
    },
  );

  it('requires authentication and never persists the private input or result', async () => {
    const transport = vi.fn<typeof fetch>(async () => json(empty));
    const subject = await setup(transport);
    const before = [...subject.secure.entries()];
    await subject.runtime.requestRecommendation(input, new AbortController().signal);
    expect([...subject.secure.entries()]).toEqual(before);
    await subject.runtime.logout('current');
    expect(await subject.runtime.requestRecommendation(input, new AbortController().signal)).toEqual({ kind: 'auth-required' });
    expect(transport).toHaveBeenCalledOnce();
  });
});

describe('Native preference Auth ownership', () => {
  const input = { kind: 'write', preferenceText: '조용한 전시' } as const;
  const json = (value: unknown, status = 200, media = 'application/json') => new Response(JSON.stringify(value), {
    status, headers: { 'Content-Type': media, 'Cache-Control': 'no-store' },
  });
  const setup = async (transport: (...args: Parameters<typeof fetch>) => Promise<Response>) => {
    const subject = await fixture(undefined, false, undefined, { preferenceRequester: new AuthenticatedNativePreferenceRequester({ apiOrigin: 'https://api.pinpop.test', fetch: transport as typeof fetch }) });
    await openLogin(subject); await subject.runtime.handleLink(membershipLink()); return subject;
  };
  it.each([false, true])('bounds expired-token recovery to one identical PUT (repeated denial: %s)', async repeated => {
    const denied = problem('AUTH_ACCESS_EXPIRED').problem!;
    const transport = vi.fn<typeof fetch>(async (_url, init) => repeated || new Headers(init?.headers).get('Authorization') === 'Bearer ' + TOKENS.accessToken
      ? json(denied, denied.status, 'application/problem+json') : json({ preferenceText: input.preferenceText }));
    const subject = await setup(transport); subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
    const result = await subject.runtime.requestRecommendationPreference(input, new AbortController().signal);
    expect(result.kind).toBe(repeated ? 'auth' : 'success');
    expect(transport).toHaveBeenCalledTimes(2); expect(subject.api.refresh).toHaveBeenCalledOnce();
    expect(transport.mock.calls[0]![1]!.body).toBe(transport.mock.calls[1]![1]!.body);
  });
  it.each(['AUTH_PROVIDER_UNAVAILABLE', 'AUTH_INTERNAL_RETRYABLE'] as const)(
    'keeps late %s PUT unknown after concurrent credential refresh without replay', async code => {
      let complete!: (value: Response) => void;
      const transport = vi.fn<typeof fetch>(() => new Promise(resolve => { complete = resolve; }));
      const subject = await setup(transport);
      const pending = subject.runtime.requestRecommendationPreference(input, new AbortController().signal);
      subject.api.refresh.mockResolvedValueOnce(SECOND_TOKENS);
      expect(await subject.runtime.refreshSavedPlaceSession(subject.runtime.getSavedPlacePrincipalEpoch())).toBe('completed');
      const denied = problem(code).problem!; complete(json(denied, denied.status, 'application/problem+json'));
      expect(await pending).toMatchObject({ kind: 'auth', outcomeUnknown: true });
      expect(transport).toHaveBeenCalledOnce(); expect(subject.api.refresh).toHaveBeenCalledOnce();
    });
});

describe('KakaoTalk bound native login', () => {
  function deferred<T>() {
    let resolve!: (value: T) => void;
    const promise = new Promise<T>((settle) => { resolve = settle; });
    return { promise, resolve };
  }
  async function sdkFixture() {
    const proof = deferred<import('../../../modules/pinpop-kakao-login').KakaoNativeResult>();
    const cancel = vi.fn(async () => undefined);
    const kakao = {
      availability: vi.fn(async () => 'available' as const),
      authenticate: vi.fn(() => ({ result: proof.promise, cancel })),
    };
    const state = await fixture(undefined, false, undefined, { kakao });
    await state.runtime.boot();
    return { ...state, kakao, proof, cancel };
  }
  const credential = { kind: 'credential' as const, accessToken: 'synthetic-kakao-sdk-proof' };
  async function opened(s: Awaited<ReturnType<typeof sdkFixture>>) {
    const flight = s.runtime.startLogin('me', 71);
    await vi.waitFor(() => expect(s.kakao.authenticate).toHaveBeenCalledTimes(1));
    return { flight, epoch: (s.runtime.getSnapshot() as { kakaoAttempt: number }).kakaoAttempt };
  }

  it('durably saves the verifier before SDK launch, submits once and uses write-before-confirm', async () => {
    const s = await sdkFixture();
    const { flight } = await opened(s);
    const handoff = s.vault.snapshot().handoff!;
    expect(handoff).not.toBeNull();
    expect(s.secure.get(NATIVE_AUTH_VAULT_KEY)).toContain(handoff.verifier);
    expect(s.runtime.startLogin()).toBe(flight);
    s.proof.resolve(credential);
    await flight;
    expect(s.api.completeKakaoNativeLogin).toHaveBeenCalledExactlyOnceWith({ state: OPAQUE, verifier: handoff.verifier, accessToken: credential.accessToken });
    expect(s.api.exchangeTicket).toHaveBeenCalledWith(MEMBERSHIP_TICKET, handoff.verifier);
    expect(s.runtime.getSnapshot().phase).toBe('authenticated');
    expect(s.events.lastIndexOf('api-confirm')).toBeGreaterThan(s.events.findIndex(e => e.startsWith('secure-write:')));
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
    expect(JSON.stringify([...s.secure])).not.toContain(credential.accessToken);
    expect(JSON.stringify(s.runtime.getSnapshot())).not.toContain(credential.accessToken);
  });

  it.each(['unavailable', 'false', 'http'] as const)('uses old start before SDK attempt for %s', async (condition) => {
    const s = await sdkFixture();
    if (condition === 'unavailable') s.kakao.availability.mockResolvedValue('unavailable' as never);
    if (condition === 'false') s.api.kakaoNativeCapabilities.mockResolvedValue({ enabled: false });
    if (condition === 'http') s.api.supportsKakaoNativeLogin.mockReturnValue(false);
    await s.runtime.startLogin();
    expect(s.api.startLogin).toHaveBeenCalledTimes(1);
    expect(s.api.startKakaoNativeLogin).not.toHaveBeenCalled();
    expect(s.kakao.authenticate).not.toHaveBeenCalled();
    expect(s.browser.openAuthorization).toHaveBeenCalledTimes(1);
    if (condition !== 'false') expect(s.api.kakaoNativeCapabilities).not.toHaveBeenCalled();
  });

  it.each([new NativeAuthApiFailure('transport'), new NativeAuthApiFailure('contract')])('capability failure requires explicit retry/browser choice', async (error) => {
    const s = await sdkFixture();
    s.api.kakaoNativeCapabilities.mockRejectedValue(error);
    await s.runtime.startLogin();
    expect(s.runtime.getSnapshot()).toMatchObject({ phase: 'retryable-error', reason: 'kakao-capability' });
    expect(s.api.startLogin).not.toHaveBeenCalled();
    expect(s.api.startKakaoNativeLogin).not.toHaveBeenCalled();
    await s.runtime.startBrowserLogin();
    expect(s.api.kakaoNativeCapabilities).toHaveBeenCalledTimes(1);
    expect(s.api.startLogin).toHaveBeenCalledTimes(1);
  });

  it('enforces Retry-After for both explicit choices', async () => {
    const s = await sdkFixture();
    s.api.kakaoNativeCapabilities.mockRejectedValue(problem('AUTH_RATE_LIMITED'));
    await s.runtime.startLogin();
    await s.runtime.startBrowserLogin();
    await s.runtime.startLogin();
    expect(s.api.startLogin).not.toHaveBeenCalled();
    expect(s.api.kakaoNativeCapabilities).toHaveBeenCalledTimes(1);
  });

  it('confirmed launch failure opens the same server attempt once', async () => {
    const s = await sdkFixture();
    const { flight } = await opened(s);
    s.proof.resolve({ kind: 'launch-unavailable' });
    await flight;
    expect(s.api.startLogin).not.toHaveBeenCalled();
    expect(s.api.startKakaoNativeLogin).toHaveBeenCalledTimes(1);
    expect(s.browser.openAuthorization).toHaveBeenCalledExactlyOnceWith(expect.stringContaining('state=sdk-bound'), expect.any(Number));
    expect(s.api.completeKakaoNativeLogin).not.toHaveBeenCalled();
  });

  it.each(['cancelled', 'failed', 'busy'] as const)('never automatically falls back after SDK %s', async (kind) => {
    const s = await sdkFixture();
    const { flight } = await opened(s);
    s.proof.resolve({ kind });
    await flight;
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
    expect(s.api.completeKakaoNativeLogin).not.toHaveBeenCalled();
    expect(s.vault.snapshot().handoff).toBeNull();
  });

  it('busy physical lease offers an explicit browser path without a new SDK attempt', async () => {
    const s = await sdkFixture();
    s.kakao.availability.mockResolvedValue('busy' as never);
    await s.runtime.startLogin();
    expect(s.runtime.getSnapshot()).toMatchObject({ reason: 'kakao-busy' });
    expect(s.api.kakaoNativeCapabilities).not.toHaveBeenCalled();
    await s.runtime.startBrowserLogin();
    expect(s.api.startLogin).toHaveBeenCalledTimes(1);
  });

  it('inactive/active preserves the SDK attempt', async () => {
    const s = await sdkFixture();
    const { flight } = await opened(s);
    const lease = s.runtime.invalidatePrincipalBindings();
    await s.runtime.onForeground(lease);
    s.proof.resolve(credential);
    await flight;
    expect(s.api.completeKakaoNativeLogin).toHaveBeenCalledTimes(1);
    expect(s.cancel).not.toHaveBeenCalled();
  });

  it.each(['cancel', 'logout', 'clear', 'retire'] as const)('%s fences a late SDK callback', async (action) => {
    const s = await sdkFixture();
    const { flight, epoch } = await opened(s);
    if (action === 'cancel') await s.runtime.cancelKakaoLogin(epoch);
    if (action === 'logout') await s.runtime.logout('current');
    if (action === 'clear') await s.runtime.clearLocalSession();
    if (action === 'retire') await s.runtime.retireKakaoLoginOwner();
    s.proof.resolve(credential);
    await flight;
    expect(s.api.completeKakaoNativeLogin).not.toHaveBeenCalled();
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
    expect(s.cancel).toHaveBeenCalledTimes(1);
    expect(s.vault.snapshot().handoff).toBeNull();
  });

  it('stale presentation cleanup cannot cancel a newer SDK attempt', async () => {
    const s = await sdkFixture();
    const first = await opened(s);
    await s.runtime.cancelKakaoLogin(first.epoch);
    const second = s.runtime.startLogin();
    await vi.waitFor(() => expect(s.kakao.authenticate).toHaveBeenCalledTimes(2));
    await s.runtime.cancelKakaoLogin(first.epoch);
    s.proof.resolve(credential);
    await Promise.all([first.flight, second]);
    expect(s.api.completeKakaoNativeLogin).toHaveBeenCalledTimes(1);
  });

  it('a cancelled old SDK result cannot clear a new manual browser handoff', async () => {
    const s = await sdkFixture();
    const first = await opened(s);
    await s.runtime.cancelKakaoLogin(first.epoch);
    await s.runtime.startBrowserLogin();
    const current = s.vault.snapshot().handoff;
    s.proof.resolve(credential);
    await first.flight;
    expect(s.vault.snapshot().handoff).toEqual(current);
    expect(s.runtime.getSnapshot().phase).toBe('waiting-for-link');
    expect(s.api.completeKakaoNativeLogin).not.toHaveBeenCalled();
  });

  it('a lost complete response is never replayed and explicit retry starts anew', async () => {
    const s = await sdkFixture();
    s.api.completeKakaoNativeLogin.mockRejectedValue(new NativeAuthApiFailure('transport'));
    const { flight } = await opened(s);
    s.proof.resolve(credential);
    await flight;
    expect(s.runtime.getSnapshot()).toMatchObject({ phase: 'retryable-error', reason: 'kakao-result-unknown' });
    expect(s.api.completeKakaoNativeLogin).toHaveBeenCalledTimes(1);
    expect(s.vault.snapshot().handoff).toBeNull();
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
    await s.runtime.retry();
    expect(s.api.startKakaoNativeLogin).toHaveBeenCalledTimes(2);
  });

  it('a verifier write failure opens neither SDK nor browser', async () => {
    const s = await sdkFixture();
    vi.spyOn(s.vault, 'saveLoginHandoff').mockRejectedValue(new (await import('./auth-vault')).NativeAuthVaultFailure('unavailable'));
    await s.runtime.startLogin();
    expect(s.kakao.authenticate).not.toHaveBeenCalled();
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
    expect(s.runtime.getSnapshot().phase).toBe('storage-unavailable');
  });

  it('owner retirement drains an already-started verifier write and selected cleanup', async () => {
    const s = await sdkFixture();
    const save = s.vault.saveLoginHandoff.bind(s.vault);
    const gate = deferred<void>();
    const entered = deferred<void>();
    vi.spyOn(s.vault, 'saveLoginHandoff').mockImplementation(async (...args) => {
      entered.resolve(); await gate.promise; return save(...args);
    });
    const flight = s.runtime.startLogin();
    await entered.promise;
    let retired = false;
    const retiring = s.runtime.retireKakaoLoginOwner().then(() => { retired = true; });
    await Promise.resolve();
    expect(retired).toBe(false);
    gate.resolve();
    await Promise.all([flight, retiring]);
    expect(s.vault.snapshot().handoff).toBeNull();
    expect(s.kakao.authenticate).not.toHaveBeenCalled();
  });

  it('cancelling while capability is pending prevents start and any vault mutation', async () => {
    const s = await sdkFixture();
    const gate = deferred<unknown>();
    s.api.kakaoNativeCapabilities.mockReturnValue(gate.promise);
    const flight = s.runtime.startLogin();
    await vi.waitFor(() => expect(s.api.kakaoNativeCapabilities).toHaveBeenCalledTimes(1));
    const epoch = (s.runtime.getSnapshot() as { kakaoAttempt: number }).kakaoAttempt;
    await s.runtime.cancelKakaoLogin(epoch);
    gate.resolve({ enabled: true });
    await flight;
    expect(s.api.startKakaoNativeLogin).not.toHaveBeenCalled();
    expect(s.vault.snapshot().handoff).toBeNull();
  });
  it('SDK signup keeps policy acceptance explicit and the existing verifier-bound continuation', async () => {
    const s = await sdkFixture();
    s.api.completeKakaoNativeLogin.mockResolvedValue({ schemaVersion: '1', kind: 'signup-policy-required', signupTicket: SIGNUP_TICKET, returnTarget: 'me', expiresAt: '2026-08-15T07:40:00Z' });
    const { flight, epoch } = await opened(s);
    s.proof.resolve(credential);
    await flight;
    expect(s.runtime.getSnapshot().phase).toBe('signup-policy-required');
    expect(s.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);
    await s.runtime.cancelKakaoLogin(epoch);
    expect(s.vault.snapshot().handoff?.signup?.ticket).toBe(SIGNUP_TICKET);
    expect(s.api.completeSignup).not.toHaveBeenCalled();
    expect(s.api.exchangeTicket).not.toHaveBeenCalled();
  });

  it('cancel during complete discards the resulting ticket and never exchanges it', async () => {
    const s = await sdkFixture();
    const complete = deferred<unknown>();
    s.api.completeKakaoNativeLogin.mockReturnValue(complete.promise);
    const { flight, epoch } = await opened(s);
    s.proof.resolve(credential);
    await vi.waitFor(() => expect(s.api.completeKakaoNativeLogin).toHaveBeenCalledTimes(1));
    await s.runtime.cancelKakaoLogin(epoch);
    complete.resolve({ kind: 'membership-ticket', ticket: MEMBERSHIP_TICKET, returnTarget: 'me', expiresAt: '2026-08-15T07:30:30Z' });
    await flight;
    expect(s.api.exchangeTicket).not.toHaveBeenCalled();
    expect(s.vault.snapshot().handoff).toBeNull();
  });

  it('an expired SDK attempt never submits its access token', async () => {
    const s = await sdkFixture();
    const { flight } = await opened(s);
    // The fixture clock is owned by the underlying runtime fixture, so replace the server expiry.
    // An immediate expired start is also rejected before opening the SDK.
    s.proof.resolve({ kind: 'cancelled' }); await flight;
    s.api.startKakaoNativeLogin.mockResolvedValue({
      state: OPAQUE, authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?state=expired', expiresAt: '2026-08-15T07:29:59Z',
    });
    await s.runtime.startLogin();
    expect(s.kakao.authenticate).toHaveBeenCalledTimes(1);
    expect(s.api.completeKakaoNativeLogin).not.toHaveBeenCalled();
    expect(s.browser.openAuthorization).not.toHaveBeenCalled();
  });

});


it('does not send a day mutation frozen for an old owner after waiting for refresh', async () => {
  const {dayResponse, dayDetail, DAY_EPOCH} = await import('../execution-queue/day-itinerary-test-fixtures');
  const {AuthenticatedNativeRecommendationRequester} = await import('./recommendation-request/request');
  const {prepareNativeDayMutation} = await import('./course-schedule-request/request');
  const recommendationRequester = new AuthenticatedNativeRecommendationRequester({apiOrigin: 'https://api.pinpop.test', fetch: vi.fn(async () => new Response(JSON.stringify(dayResponse()), {headers: {'Content-Type': 'application/json'}})) as typeof fetch});
  const subject = await fixture(undefined, false, 'NAVER_V1', {recommendationRequester});
  await openLogin(subject); await subject.runtime.handleLink(membershipLink());
  expect((await subject.runtime.requestDayRecommendation({query: '하루', scope: 'ALL_PLACES'}, new AbortController().signal)).kind).toBe('success');
  const dayMutate = vi.fn(); Object.assign(subject.courseScheduleRequester, {dayMutate});
  const detail = dayDetail(), snapshot = prepareNativeDayMutation({name: '하루', plannedForDate: '2026-11-14', stops: detail.timetable!.stops}, {key: '20000000-0000-4000-8000-000000000001', expectedRevision: null}, DAY_EPOCH);
  let release!: (value: typeof TOKENS) => void;
  subject.api.refresh.mockImplementationOnce(() => new Promise(done => {release = done;}));
  const refreshing = subject.runtime.refreshSavedPlaceSession(subject.runtime.getSavedPlacePrincipalEpoch());
  await vi.waitFor(() => expect(release).toBeTypeOf('function'));
  const pending = subject.runtime.mutateDayItinerary(snapshot, new AbortController().signal);
  await subject.runtime.clearLocalSession(); release(TOKENS); await refreshing;
  expect((await pending).kind).toBe('transport'); expect(dayMutate).not.toHaveBeenCalled();
});
