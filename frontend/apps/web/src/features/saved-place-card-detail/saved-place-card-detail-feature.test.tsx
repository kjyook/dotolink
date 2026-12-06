import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

// Node-only hook adapter, following the URL preview suite. Exercise the actual feature
// callbacks and HTTP requester without mounting a browser or adding a test dependency.
const hooks = vi.hoisted(() => {
  type Slot = { value?: unknown; deps?: readonly unknown[]; cleanup?: () => void };
  const slots: Slot[] = [];
  let cursor = 0;
  let effects: (() => void)[] = [];
  const same = (a?: readonly unknown[], b?: readonly unknown[]) =>
    a !== undefined &&
    b !== undefined &&
    a.length === b.length &&
    a.every((value, index) => Object.is(value, b[index]));
  const next = () => slots[cursor++] ?? (slots[cursor - 1] = {});
  const memo = <T,>(factory: () => T, deps?: readonly unknown[]): T => {
    const slot = next();
    if (!same(slot.deps, deps)) {
      slot.value = factory();
      slot.deps = deps;
    }
    return slot.value as T;
  };
  const effect = (run: () => void | (() => void), deps?: readonly unknown[]) => {
    const slot = next();
    if (!same(slot.deps, deps)) {
      effects.push(() => {
        slot.cleanup?.();
        slot.cleanup = run() || undefined;
        slot.deps = deps;
      });
    }
  };
  return {
    begin() {
      cursor = 0;
    },
    flush() {
      const pending = effects;
      effects = [];
      pending.forEach((run) => run());
    },
    reset() {
      slots.forEach((slot) => slot.cleanup?.());
      slots.length = 0;
      effects = [];
      cursor = 0;
    },
    useMemo: memo,
    useCallback: <T,>(callback: T, deps?: readonly unknown[]) => memo(() => callback, deps),
    useEffect: effect,
    useLayoutEffect: effect,
    useRef: <T,>(value: T) => memo(() => ({ current: value }), []),
    useState: <T,>(initial: T | (() => T)) => {
      const slot = next();
      if (!('value' in slot))
        slot.value = typeof initial === 'function' ? (initial as () => T)() : initial;
      return [
        slot.value as T,
        (value: T) => {
          slot.value = value;
        },
      ] as const;
    },
    useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
  };
});
const auth = vi.hoisted(() => ({
  principalEpoch: 1,
  state: { kind: 'authenticated', account: { policyAcceptanceRequired: false } },
  currentPrincipalEpoch: () => auth.principalEpoch,
  handleSavedPlaceLibraryAuthProjection: vi.fn(),
  recoverSavedPlaceLibraryAuth: vi.fn(async () => false),
  registerPrivatePrincipalCleanup: vi.fn(),
  login: vi.fn(),
  submitPolicy: vi.fn(),
}));
vi.mock('react', async (original) => ({ ...(await original<typeof import('react')>()), ...hooks }));
vi.mock('@/features/auth', async () => ({
  ...(await import('../auth/saved-place-library-ux-request/request')),
  requestSavedPlaceVisitState: vi.fn(async () => ({
    kind: 'success',
    value: { visitCount: 0 },
  })),
  useAuth: () => auth,
}));
vi.mock('./saved-place-card-detail-controller', () => ({
  WebSavedPlaceCardDetailController: class {
    subscribe = () => () => undefined;
    snapshot = () => null;
    presentationDetails = () => null;
    updatePort() {}
    updateReduceMotion() {}
    start() {}
    unavailableBeforeStart() {}
    principalChanged() {}
    dispose() {}
  },
}));
vi.mock('./saved-place-card-detail-screen', () => ({
  SavedPlaceCardDetailScreen: 'detail-screen',
}));
import {
  SavedPlaceCardDetailFeature,
  SavedPlaceCardDetailSheetFeature,
} from './saved-place-card-detail-feature';
import type { SavedPlaceCardDetailScreenProps } from './saved-place-card-detail-screen';

const CARD = '19500000-0000-4000-8000-000000000001';
const fetchMock = vi.fn<typeof fetch>();
const response = (value: unknown, status = 200, etag?: string) => {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': status === 200 ? 'application/json' : 'application/problem+json',
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...(etag ? { ETag: etag } : {}),
    },
  });
};
const favoriteResponse = (favorite: boolean, revision: number) =>
  response(
    {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: CARD,
      favorite,
      revision,
    },
    200,
    `"pplc1.${CARD}.${revision}"`,
  );
const problemResponse = (status = 503, code = 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE') =>
  response(
    {
      type: 'https://pinpop.example/problems/saved-place-library',
      title: 'Saved place library request failed',
      status,
      code,
      retryable: status === 503,
    },
    status,
  );
let presentation: 'standalone' | 'sheet' = 'standalone';
function render(): SavedPlaceCardDetailScreenProps {
  hooks.begin();
  const session =
    presentation === 'standalone'
      ? SavedPlaceCardDetailFeature()
      : SavedPlaceCardDetailSheetFeature({
          cardId: CARD,
          categoryLabel: '카페',
          visible: true,
          onDismiss: () => undefined,
        });
  // Both public entries render the same keyed session; execute its hooks before
  // observing presentation props in this Node-only adapter.
  const screen = session.type(session.props);
  hooks.flush();
  return screen.props;
}
async function settle(phase: string) {
  await vi.waitFor(() => expect(render().favorite.phase).toBe(phase));
  return render();
}
beforeEach(() => {
  auth.principalEpoch = 1;
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('document', { cookie: `__Host-pinpop_csrf=${'A'.repeat(43)}` });
  vi.stubGlobal('window', {
    location: { pathname: `/archive/${CARD}`, search: '', replace: vi.fn() },
  });
  fetchMock.mockResolvedValueOnce(favoriteResponse(false, 1));
});
afterEach(() => {
  hooks.reset();
  vi.unstubAllGlobals();
});

describe.each(['standalone', 'sheet'] as const)('%s detail favorite mutation recovery', (mode) => {
  beforeEach(() => {
    presentation = mode;
  });
  it.each(['typed 503', 'transport ambiguity'])(
    'replays the frozen PUT after %s, without an intervening GET',
    async (failure) => {
      const screen = await settle('ready');
      if (failure === 'typed 503') fetchMock.mockResolvedValueOnce(problemResponse());
      else fetchMock.mockRejectedValueOnce(new TypeError('network unavailable'));
      screen.onFavorite?.();
      const unknown = await settle('unknown');
      expect(unknown.favorite).toEqual({ phase: 'unknown', value: false });
      expect(fetchMock.mock.calls.map(([, init]) => init?.method)).toEqual(['GET', 'PUT']);

      fetchMock.mockResolvedValueOnce(favoriteResponse(true, 2));
      unknown.onFavorite?.();
      expect((await settle('ready')).favorite).toEqual({
        phase: 'ready',
        value: true,
        revision: 2,
      });
      const first = fetchMock.mock.calls[1]!;
      const replay = fetchMock.mock.calls[2]!;
      expect(fetchMock.mock.calls.map(([, init]) => init?.method)).toEqual(['GET', 'PUT', 'PUT']);
      expect(replay[0]).toBe(first[0]);
      expect(replay[1]?.body).toBe(first[1]?.body);
      expect(replay[1]?.body).toBe('{"favorite":true}');
      expect(Object.fromEntries(new Headers(replay[1]?.headers))).toEqual(
        Object.fromEntries(new Headers(first[1]?.headers)),
      );
      expect(new Headers(replay[1]?.headers).get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
      expect(new Headers(replay[1]?.headers).get('If-Match')).toBe(`"pplc1.${CARD}.1"`);
    },
  );

  it('keeps the same attempt through repeated 503s and blocks duplicate pending presses', async () => {
    const screen = await settle('ready');
    fetchMock.mockResolvedValueOnce(problemResponse());
    screen.onFavorite?.();
    const unknown = await settle('unknown');
    fetchMock.mockResolvedValueOnce(problemResponse());
    unknown.onFavorite?.();
    const again = await settle('unknown');

    let complete!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(
      new Promise((resolve) => {
        complete = resolve;
      }),
    );
    again.onFavorite?.();
    again.onFavorite?.();
    expect(render().favorite).toEqual({ phase: 'saving', value: false });
    expect(fetchMock).toHaveBeenCalledTimes(4);
    complete(favoriteResponse(true, 2));
    expect((await settle('ready')).favorite).toEqual({ phase: 'ready', value: true, revision: 2 });
    const attempts = fetchMock.mock.calls.slice(1).map(([, init]) => ({
      method: init?.method,
      body: init?.body,
      headers: Object.fromEntries(new Headers(init?.headers)),
    }));
    expect(attempts).toEqual([attempts[0], attempts[0], attempts[0]]);
  });

  it('refreshes current state on revision conflict rather than replaying a stale write', async () => {
    const screen = await settle('ready');
    fetchMock.mockResolvedValueOnce(problemResponse(409, 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT'));
    fetchMock.mockResolvedValueOnce(favoriteResponse(true, 3));
    screen.onFavorite?.();
    expect((await settle('ready')).favorite).toEqual({ phase: 'ready', value: true, revision: 3 });
    expect(fetchMock.mock.calls.map(([, init]) => init?.method)).toEqual(['GET', 'PUT', 'GET']);
  });

  it('does not replay an ambiguous attempt under a changed principal', async () => {
    const screen = await settle('ready');
    fetchMock.mockResolvedValueOnce(problemResponse());
    screen.onFavorite?.();
    const unknown = await settle('unknown');
    auth.principalEpoch = 2;
    unknown.onFavorite?.();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    fetchMock.mockResolvedValueOnce(favoriteResponse(false, 7));
    expect((await settle('ready')).favorite).toEqual({ phase: 'ready', value: false, revision: 7 });
    expect(fetchMock.mock.calls.map(([, init]) => init?.method)).toEqual(['GET', 'PUT', 'GET']);
  });
});
