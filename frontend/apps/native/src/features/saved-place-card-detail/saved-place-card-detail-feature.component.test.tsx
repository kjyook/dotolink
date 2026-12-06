vi.mock('../map', () => ({openNativeNaverMap: vi.fn()}));
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { Linking } from 'react-native';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }
  interface MemoSlot {
    deps?: readonly unknown[];
    value: unknown;
  }
  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    memoIndex: 0,
    memoSlots: [] as MemoSlot[],
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.memoIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      runtime.effectSlots.forEach((effect) => effect.cleanup?.());
      runtime.effectSlots = [];
      runtime.memoSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return;
      previous?.cleanup?.();
      const cleanup = effect();
      runtime.effectSlots[index] = {
        cleanup: typeof cleanup === 'function' ? cleanup : undefined,
        deps,
      };
    },
    useMemo<T>(factory: () => T, deps?: readonly unknown[]): T {
      const index = runtime.memoIndex++;
      const previous = runtime.memoSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return previous.value as T;
      const value = factory();
      runtime.memoSlots[index] = { deps, value };
      return value;
    },
    useRef<T>(initialValue: T) {
      const [reference] = runtime.useState(() => ({ current: initialValue }));
      return reference;
    },
    useState<T>(initialValue: T | (() => T)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] =
          typeof initialValue === 'function' ? (initialValue as () => T)() : initialValue;
      }
      const setValue = (nextValue: T | ((previous: T) => T)) => {
        const previous = runtime.stateSlots[index] as T;
        runtime.stateSlots[index] =
          typeof nextValue === 'function' ? (nextValue as (value: T) => T)(previous) : nextValue;
      };
      return [runtime.stateSlots[index] as T, setValue] as const;
    },
  };
  return runtime;
});

const controllerHarness = vi.hoisted(() => {
  const state = {
    phase: 'READY',
    principalEpoch: 7,
    presentation: {},
    auth: null,
    activeRequest: null,
    canonicalCardId: '19500000-0000-4000-8000-000000000001',
  };
  const details = { addressCopyValue: '서울 성동구', citations: [], summaryTopics: [] };
  return {
    real: false,
    instances: [] as any[],
    reset() {
      this.instances = [];
      this.real = false;
    },
    state,
    details,
  };
});

const imageQuery = vi.hoisted(() => ({ props: null as any, images: {} as any }));
const auth = vi.hoisted(() => ({
  sharedEnrichment:null as any,
  enrichmentIntents: undefined as any,
  placeImagesEnabled: false,
  requestSavedPlaceImages: vi.fn(),
  confirmSavedPlaceSession: vi.fn(async () => 'completed' as const),
  createSavedPlaceLibraryIdempotencyKey: vi.fn(async () => '19500000-0000-4000-8000-000000000002'),
  currentSavedPlacePrincipalEpoch: vi.fn(() => 7),
  login: vi.fn(async () => undefined),
  prepareSavedPlacePolicyConsent: vi.fn(async () => true),
  refreshSavedPlaceSession: vi.fn(async () => 'completed' as const),
  reloadSavedPlaceSession: vi.fn(async () => 'completed' as const),
  requestSavedPlaceCardDetail: vi.fn(),
  requestSavedPlaceFavorite: vi.fn(),
  requestSavedPlaceFavoriteState: vi.fn(),
  requestSavedPlaceVisitState: vi.fn(),
  savedPlaceDetailAuthCleanupMarker: null as unknown,
  savedPlaceForegroundResult: null as unknown,
  savedPlacePrincipalEpoch: 7,
  savedPlaceRuntimeActive: true,
  state: { phase: 'authenticated', policyAcceptanceRequired: false } as
    { phase: 'authenticated'; policyAcceptanceRequired: false } | { phase: 'refreshing' },
}));

const screen = vi.hoisted(() => ({ props: null as any }));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useLayoutEffect: hooks.useEffect,
    useMemo: hooks.useMemo,
    useRef: hooks.useRef,
    useState: hooks.useState,
    useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
  };
});

vi.mock('react-native', () => ({
  AppState: { currentState: 'active' },
  AccessibilityInfo: {
    addEventListener: vi.fn(() => ({ remove: vi.fn() })),
    isReduceMotionEnabled: vi.fn(async () => true),
  },
  BackHandler: { addEventListener: vi.fn(() => ({ remove: vi.fn() })) },
  Clipboard: { setString: vi.fn() },
  Linking: { openURL: vi.fn(async () => undefined) },
}));

vi.mock('../auth', () => ({
  useNativeAuth: () => auth,
  SavedPlaceImagesQuery: (props: any) => {
    imageQuery.props = props;
    const child = props.children(imageQuery.images);
    return typeof child.type === 'function' ? child.type(child.props) : child;
  },
}));

vi.mock('./saved-place-card-detail-controller', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./saved-place-card-detail-controller')>();
  return {
    NativeSavedPlaceCardDetailController: class {
      applyCurrentAuthCleanup = vi.fn();
      background = vi.fn();
      back = vi.fn();
      dispose = vi.fn();
      foreground = vi.fn();
      replaceCard = vi.fn();
      retry = vi.fn();
      start = vi.fn();
      toggle = vi.fn();
      activateAuth = vi.fn();
      activateExternal = vi.fn();
      activatePlaceholder = vi.fn();
      updatePort = vi.fn();
      updatePrincipalEpoch = vi.fn();
      updateReduceMotion = vi.fn();
      constructor(...args: any[]) {
        if (controllerHarness.real) {
          const controller = new actual.NativeSavedPlaceCardDetailController(
            args[0],
            args[1],
            args[2],
            args[3],
          );
          controllerHarness.instances.push(controller);
          return controller as any;
        }
        controllerHarness.instances.push(this);
        this.background.mockImplementation((principalEpoch: number) => {
          controllerHarness.state.principalEpoch = principalEpoch;
        });
        this.foreground.mockImplementation(
          (result: { outcome: string; principalEpoch: number }, principalEpoch: number) => {
            if (result.outcome === 'SAME' && result.principalEpoch === principalEpoch) {
              controllerHarness.state.principalEpoch = principalEpoch;
            }
          },
        );
      }
      presentationDetails = () => controllerHarness.details;
      snapshot = () => controllerHarness.state;
      subscribe = () => () => undefined;
    },
  };
});

vi.mock('./saved-place-card-detail-screen', () => ({
  SavedPlaceCardDetailScreen: (props: unknown) => {
    screen.props = props;
    return null;
  },
}));

vi.mock('./saved-place-card-detail-sheet-screen',()=>({SavedPlaceCardDetailSheetScreen:(props:unknown)=>{screen.props=props;return null;}}));
import { SavedPlaceCardDetailFeature } from './saved-place-card-detail-feature';

const CARD = '19500000-0000-4000-8000-000000000001';
const favoriteValue = (favorite: boolean, revision: number) => ({
  kind: 'success' as const,
  value: {
    schemaVersion: 'pinpop-saved-place-library-favorite.v1' as const,
    cardId: CARD,
    favorite,
    revision,
  },
});
const visitValue = (visitCount: number) => ({
  kind: 'success' as const,
  value: {
    schemaVersion: 'pinpop-saved-place-visit-state.v1' as const,
    cardId: CARD,
    visitCount,
    lastVisitedAt: null,
    nextPlannedForDate: null,
    planId: null,
    planRevision: null,
  },
});
const flush = () => new Promise<void>((resolve) => setTimeout(resolve, 0));
const onFavoriteChanged = vi.fn();
const renderFeature = (
  overrides: Partial<
    import('./saved-place-card-detail-feature').SavedPlaceCardDetailFeatureProps
  > = {},
) => {
  hooks.beginRender();
  const element = SavedPlaceCardDetailFeature({
    cardId: CARD,
    initialPrincipalEpoch: 7,
    onClose: vi.fn(),
    onOpenArchiveAuth: vi.fn(),
    onFavoriteChanged,
    ...overrides,
  });
  if (typeof element.type !== 'function') return;
  const session = element.type(element.props);
  if (typeof session.type === 'function') session.type(session.props);
};

it.each(['map', 'archive'] as const)(
  'keeps full detail auth and policy return destination %s',
  async (returnTarget) => {
    renderFeature({ returnTarget });
    const port = controllerHarness.instances[0].updatePort.mock.calls.at(-1)[0];
    await port.handoffAuth({ type: 'LOGIN' }, 7);
    expect(auth.login).toHaveBeenCalledWith(returnTarget);
    await port.handoffAuth({ type: 'POLICY_CONSENT' }, 7);
    expect(auth.prepareSavedPlacePolicyConsent).toHaveBeenCalledWith(7, returnTarget);
  },
);

it('routes SHARE to the community share sheet only when the board supplies it; MORE stays a placeholder', () => {
  const original = controllerHarness.state.presentation;
  controllerHarness.state.presentation = { hero: { title: '느린 오후' } };
  try {
    const onShareToCommunity = vi.fn();
    renderFeature({ onShareToCommunity });
    const controller = controllerHarness.instances.at(-1);
    (screen.props as any).onPlaceholder('SHARE');
    expect(onShareToCommunity).toHaveBeenCalledWith({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    (screen.props as any).onPlaceholder('MORE');
    expect(controller.activatePlaceholder.mock.calls).toEqual([['MORE']]);
    renderFeature();
    (screen.props as any).onPlaceholder('SHARE');
    expect(controllerHarness.instances.at(-1).activatePlaceholder).toHaveBeenCalledWith('SHARE');
    expect(onShareToCommunity).toHaveBeenCalledOnce();
  } finally { controllerHarness.state.presentation = original; }
});

it('uses the optional schedule auth entry without changing map/archive fallback', async () => {
  const onRequestAuth = vi.fn(); renderFeature({ onRequestAuth });
  const port = controllerHarness.instances[0].updatePort.mock.calls.at(-1)[0];
  await port.handoffAuth({ type: 'LOGIN' }, 7); await port.handoffAuth({ type: 'POLICY_CONSENT' }, 7);
  expect(onRequestAuth.mock.calls).toEqual([[false, 7], [true, 7]]);
  expect(auth.login).not.toHaveBeenCalled(); expect(auth.prepareSavedPlacePolicyConsent).not.toHaveBeenCalled();
});

beforeEach(() => {
  hooks.reset();
  controllerHarness.reset();
  screen.props = null;
  auth.sharedEnrichment=null;
  auth.placeImagesEnabled = false;
  imageQuery.props = null;
  imageQuery.images = {};
  onFavoriteChanged.mockClear();
  vi.mocked(Linking.openURL)
    .mockReset()
    .mockImplementation(function (this: unknown) {
      // React Native's real method calls this._validateURL before the native opener.
      if (this !== Linking) return Promise.reject(new TypeError('Linking receiver is missing'));
      return Promise.resolve();
    });
  Object.values(auth).forEach((value) => {
    if (vi.isMockFunction(value)) value.mockClear();
  });
  auth.currentSavedPlacePrincipalEpoch.mockReturnValue(7);
  auth.createSavedPlaceLibraryIdempotencyKey
    .mockReset()
    .mockResolvedValue('19500000-0000-4000-8000-000000000002');
  auth.requestSavedPlaceFavoriteState.mockResolvedValue(favoriteValue(false, 3));
  auth.requestSavedPlaceVisitState.mockResolvedValue(visitValue(0));
  auth.requestSavedPlaceFavorite.mockResolvedValue(favoriteValue(true, 4));
  auth.savedPlaceRuntimeActive = true;
  auth.savedPlacePrincipalEpoch = 7;
  auth.savedPlaceForegroundResult = null;
  auth.savedPlaceDetailAuthCleanupMarker = null;
  auth.state = { phase: 'authenticated', policyAcceptanceRequired: false };
  controllerHarness.state.principalEpoch = 7;
});

describe('Native saved-place detail private auxiliary lifecycle', () => {
  it('uses the Auth-owned image capability and connects card, owner, visibility and fallback', () => {
    renderFeature();
    expect(imageQuery.props).toBeNull();
    expect(screen.props.placeImages).toBeUndefined();
    auth.placeImagesEnabled = true;
    renderFeature();
    expect(imageQuery.props).toMatchObject({
      cardIds: [CARD],
      generation: CARD,
      ownerEpoch: 7,
      active: true,
    });
    expect(imageQuery.props.port.request).toBe(auth.requestSavedPlaceImages);
    expect(imageQuery.props.port.currentOwner()).toBe(7);
    expect(screen.props.placeImages).toEqual([]);
    renderFeature({ active: false });
    expect(imageQuery.props.active).toBe(false);
  });

  it.each([
    ['source', 'https://example.com/place-source'],
    ['original', 'https://www.instagram.com/p/example/'],
    ['search', 'https://map.kakao.com/link/search/fixture'],
  ])('preserves the Linking receiver when opening a verified %s URL', async (_kind, url) => {
    renderFeature();
    const controller = controllerHarness.instances[0]!;
    const port = controller.updatePort.mock.calls.at(-1)![0];

    await expect(port.openExternal(url)).resolves.toBeUndefined();

    expect(Linking.openURL).toHaveBeenCalledExactlyOnceWith(url);
  });

  it('propagates a native opener rejection to the controller failure handling', async () => {
    renderFeature();
    const controller = controllerHarness.instances[0]!;
    const port = controller.updatePort.mock.calls.at(-1)![0];
    const failure = new Error('native opener rejected');
    vi.mocked(Linking.openURL).mockRejectedValueOnce(failure);

    await expect(port.openExternal('https://example.com/place-source')).rejects.toBe(failure);
    expect(Linking.openURL).toHaveBeenCalledOnce();
  });

  it('waits for an opening refresh to authenticate before starting detail exactly once', async () => {
    auth.state = { phase: 'refreshing' };
    renderFeature();
    await flush();
    renderFeature();
    const controller = controllerHarness.instances[0]!;
    expect(controller.start).not.toHaveBeenCalled();

    auth.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    renderFeature();
    renderFeature();

    expect(controller.start).toHaveBeenCalledOnce();
    expect(controller.start).toHaveBeenCalledWith(7);
  });

  it('starts favorite and visit reads independently after validated detail admission', async () => {
    renderFeature();
    await flush();
    renderFeature();

    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledWith(CARD, expect.any(AbortSignal));
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledWith(CARD, expect.any(AbortSignal));
    expect(screen.props.favorite).toEqual({ phase: 'ready', value: false, revision: 3 });
    expect(screen.props.visit).toEqual({ phase: 'ready', value: 0 });
  });

  it('admits only one favorite mutation while its idempotency key is being created', async () => {
    let resolveKey!: (key: string) => void;
    auth.createSavedPlaceLibraryIdempotencyKey.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveKey = resolve;
        }),
    );
    renderFeature();
    await flush();
    renderFeature();

    screen.props.onFavorite();
    screen.props.onFavorite();

    expect(auth.createSavedPlaceLibraryIdempotencyKey).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavorite).not.toHaveBeenCalled();

    resolveKey('19500000-0000-4000-8000-000000000002');
    await flush();

    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(1);
  });

  it('replays an unknown favorite result with the exact frozen attempt', async () => {
    auth.requestSavedPlaceFavorite
      .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: true })
      .mockResolvedValueOnce(favoriteValue(true, 4));
    renderFeature();
    await flush();
    renderFeature();

    screen.props.onFavorite();
    await flush();
    renderFeature();
    expect(screen.props.favorite).toEqual({ phase: 'unknown', value: false });
    screen.props.onFavorite();
    await flush();

    expect(auth.createSavedPlaceLibraryIdempotencyKey).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(2);
    expect(auth.requestSavedPlaceFavorite.mock.calls[1]?.slice(0, 4)).toEqual(
      auth.requestSavedPlaceFavorite.mock.calls[0]?.slice(0, 4),
    );
    expect(onFavoriteChanged).toHaveBeenCalledTimes(1);
  });

  it('preserves an in-flight favorite intent through established same-lineage refresh', async () => {
    let resolveFavorite!: (value: ReturnType<typeof favoriteValue>) => void;
    auth.requestSavedPlaceFavorite.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveFavorite = resolve;
        }),
    );
    renderFeature();
    await flush();
    renderFeature();
    screen.props.onFavorite();
    await flush();
    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(1);
    const frozenTuple = auth.requestSavedPlaceFavorite.mock.calls[0]!.slice(0, 4);

    auth.state = { phase: 'refreshing' };
    renderFeature();
    expect(screen.props.auxiliaryActionsEnabled).toBe(false);
    expect(screen.props.favorite).toEqual({ phase: 'saving', value: true });

    resolveFavorite(favoriteValue(true, 4));
    await flush();
    renderFeature();
    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavorite.mock.calls[0]!.slice(0, 4)).toEqual(frozenTuple);
    expect(screen.props.favorite).toEqual({ phase: 'ready', value: true, revision: 4 });
    expect(screen.props.auxiliaryActionsEnabled).toBe(false);
    expect(onFavoriteChanged).toHaveBeenCalledOnce();

    auth.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    renderFeature();
    expect(screen.props.auxiliaryActionsEnabled).toBe(true);
  });

  it('keeps parallel auxiliary reads alive while the active session refreshes', async () => {
    let resolveFavoriteRead!: (value: ReturnType<typeof favoriteValue>) => void;
    let resolveVisitRead!: (value: ReturnType<typeof visitValue>) => void;
    auth.requestSavedPlaceFavoriteState.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveFavoriteRead = resolve;
        }),
    );
    auth.requestSavedPlaceVisitState.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveVisitRead = resolve;
        }),
    );
    renderFeature();
    auth.state = { phase: 'refreshing' };
    renderFeature();
    expect(screen.props.auxiliaryActionsEnabled).toBe(false);

    resolveFavoriteRead(favoriteValue(false, 3));
    resolveVisitRead(visitValue(2));
    await flush();
    renderFeature();

    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(1);
    expect(screen.props.favorite).toEqual({ phase: 'ready', value: false, revision: 3 });
    expect(screen.props.visit).toEqual({ phase: 'ready', value: 2 });
    expect(screen.props.auxiliaryActionsEnabled).toBe(false);
  });

  it('does not let an aborted old mutation completion unlock the new foreground mutation', async () => {
    let resolveOld!: (value: { kind: 'transport'; outcomeUnknown: boolean }) => void;
    let resolveCurrent!: (value: ReturnType<typeof favoriteValue>) => void;
    auth.requestSavedPlaceFavorite
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveOld = resolve;
          }),
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveCurrent = resolve;
          }),
      );
    auth.createSavedPlaceLibraryIdempotencyKey
      .mockResolvedValueOnce('19500000-0000-4000-8000-000000000002')
      .mockResolvedValueOnce('19500000-0000-4000-8000-000000000003');
    renderFeature();
    await flush();
    renderFeature();
    screen.props.onFavorite();
    await flush();

    auth.savedPlaceRuntimeActive = false;
    auth.savedPlacePrincipalEpoch = 8;
    auth.currentSavedPlacePrincipalEpoch.mockReturnValue(8);
    renderFeature();
    auth.savedPlaceRuntimeActive = true;
    auth.savedPlaceForegroundResult = { generation: 1, outcome: 'SAME', principalEpoch: 8 };
    renderFeature();
    await flush();
    renderFeature();
    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(2);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(2);
    const currentFavoriteAction = screen.props.onFavorite;
    currentFavoriteAction();
    await flush();

    resolveOld({ kind: 'transport', outcomeUnknown: true });
    await flush();
    currentFavoriteAction();
    expect(auth.createSavedPlaceLibraryIdempotencyKey).toHaveBeenCalledTimes(2);

    resolveCurrent(favoriteValue(true, 4));
    await flush();
  });

  it('invalidates retained Archive when detail unmounts during a dispatched favorite mutation', async () => {
    auth.requestSavedPlaceFavorite.mockImplementationOnce(() => new Promise(() => undefined));
    renderFeature();
    await flush();
    renderFeature();
    screen.props.onFavorite();
    await flush();
    const signal = auth.requestSavedPlaceFavorite.mock.calls[0]![4];

    hooks.reset();
    await flush();

    expect(signal.aborted).toBe(true);
    expect(onFavoriteChanged).toHaveBeenCalledOnce();
  });

  it('keeps a failed favorite read independent from the valid detail and visit projection', async () => {
    auth.requestSavedPlaceFavoriteState.mockResolvedValue({
      kind: 'transport',
      outcomeUnknown: false,
    });
    renderFeature();
    await flush();
    renderFeature();

    expect(screen.props.favorite).toEqual({
      phase: 'failed',
      action: 'retry-read',
      value: null,
    });
    expect(screen.props.visit).toEqual({ phase: 'ready', value: 0 });
    expect(screen.props.state).toBe(controllerHarness.state);

    screen.props.onFavorite();
    await flush();

    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(2);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(1);
  });
});

describe('production Native detail controller source admission', () => {
  it('public card-only callback transfers once, while stale and unmounted source callbacks stay inert', async () => {
    controllerHarness.real = true;
    const { createSavedPlaceCardDetailR26Fixtures } =
      await import('@pinpop/shared/saved-place-card-detail-client');
    const { parseSavedPlaceCardDetailV2Response } =
      await import('@pinpop/shared/saved-place-card-query');
    const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
    raw.card.id = CARD;
    const response = parseSavedPlaceCardDetailV2Response(raw);
    auth.requestSavedPlaceCardDetail.mockResolvedValue({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response },
    });
    const start = vi.fn();
    renderFeature({ onStartDirections: start });
    await flush();
    renderFeature({ onStartDirections: start });
    await flush();
    renderFeature({ onStartDirections: start });
    const callback = screen.props.onDirections;
    callback();
    callback();
    expect(start).toHaveBeenCalledExactlyOnceWith(CARD);
    renderFeature({ onStartDirections: start });
    const freshCallback = screen.props.onDirections;
    hooks.reset();
    freshCallback();
    expect(start).toHaveBeenCalledOnce();
    expect(Linking.openURL).not.toHaveBeenCalled();
  });
});

it('does not restart favorite/visit reads or mutations as the real Native controller publishes elapsed ticks', async () => {
  const { createSavedPlaceCardDetailR26Fixtures } =
    await import('@pinpop/shared/saved-place-card-detail-client');
  const { parseSavedPlaceCardDetailV2Response } =
    await import('@pinpop/shared/saved-place-card-query');
  const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
  raw.card.id = CARD;
  raw.placeEnrichment = {
    status: 'PREPARING',
    researchedAt: null,
    facts: [],
    citations: [],
    summaryItems: [],
    keywords: [],
    businessHours: { status: 'NOT_READY' },
  };
  const response = parseSavedPlaceCardDetailV2Response(raw);
  controllerHarness.real = true;
  auth.requestSavedPlaceCardDetail.mockResolvedValue({
    kind: 'detail',
    result: { kind: 'DETAIL_RESPONSE', response },
  });
  vi.useFakeTimers();
  vi.setSystemTime(0);
  const startDirections = vi.fn();
  const settle = async () => {
    for (let i = 0; i < 8; i++) await Promise.resolve();
  };
  try {
    renderFeature({ onStartDirections: startDirections });
    await settle();
    renderFeature({ onStartDirections: startDirections });
    await settle();
    renderFeature({ onStartDirections: startDirections });
    await settle();
    renderFeature({ onStartDirections: startDirections });
    expect(auth.requestSavedPlaceCardDetail).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(1);
    const favorite = screen.props.favorite;
    const visit = screen.props.visit;
    await vi.advanceTimersByTimeAsync(1_000);
    renderFeature({ onStartDirections: startDirections });
    expect(screen.props.state.presentation.infoGrid[2].confirmationProgress.label).toBe('1초');
    expect(screen.props.favorite).toBe(favorite);
    expect(screen.props.visit).toBe(visit);
    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavorite).not.toHaveBeenCalled();
    expect(startDirections).not.toHaveBeenCalled();
    screen.props.onFavorite();
    await settle();
    renderFeature({ onStartDirections: startDirections });
    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(1);
    expect(screen.props.favorite).toEqual({ phase: 'ready', value: true, revision: 4 });
    await vi.advanceTimersByTimeAsync(1_001);
    renderFeature({ onStartDirections: startDirections });
    expect(screen.props.state.presentation.infoGrid[2].confirmationProgress.label).toBe('2초');
    expect(auth.requestSavedPlaceCardDetail).toHaveBeenCalledTimes(2);
    expect(auth.requestSavedPlaceFavoriteState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceVisitState).toHaveBeenCalledTimes(1);
    expect(auth.requestSavedPlaceFavorite).toHaveBeenCalledTimes(1);
    screen.props.onDirections();
    expect(startDirections).toHaveBeenCalledExactlyOnceWith(CARD);
    expect(Linking.openURL).not.toHaveBeenCalled();
  } finally {
    hooks.reset();
    vi.useRealTimers();
  }
});

it('keeps the real detail controller alive between native removal and parent arrival, then closes once', async () => {
  controllerHarness.real = true;
  const { createSavedPlaceCardDetailR26Fixtures } =
    await import('@pinpop/shared/saved-place-card-detail-client');
  const response = createSavedPlaceCardDetailR26Fixtures().maximumCaption.response;
  auth.requestSavedPlaceCardDetail.mockResolvedValue({
    kind: 'detail',
    result: { kind: 'DETAIL_RESPONSE', response },
  });
  const onClose = vi.fn();
  let dispose: (() => void) | undefined;
  const navigation = {
    requestBack: vi.fn(),
    setPolicy: vi.fn(() => () => undefined),
    disposeAfterPop: (cleanup: () => void) => {
      dispose = cleanup;
    },
  };
  renderFeature({ onClose, navigation });
  await flush();
  renderFeature({ onClose, navigation });
  const commitBack = screen.props.onBack;
  hooks.reset();
  await flush();
  expect(dispose).toBeTypeOf('function');
  expect(onClose).not.toHaveBeenCalled();
  commitBack();
  dispose!();
  commitBack();
  expect(onClose).toHaveBeenCalledOnce();
});

it.each(['SAVED', 'PERSONAL'] as const)('dispatches the %s Naver action through the existing typed native opener', async origin => {
 const {neutralDetailFixture, personalDetailFixture} = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
 const {projectSavedPlaceCardDetailPresentation} = await import('@pinpop/shared/saved-place-card-detail-client');
 const {openNativeNaverMap} = await import('../map'); vi.mocked(openNativeNaverMap).mockClear();
 const original = controllerHarness.state.presentation;
 const body = projectSavedPlaceCardDetailPresentation(origin === 'PERSONAL' ? personalDetailFixture() : neutralDetailFixture(), {placeProfile: 'NAVER_V1'});
 controllerHarness.state.presentation = body;
 try {
  renderFeature();
  const port = controllerHarness.instances[0].updatePort.mock.calls.at(-1)[0];
  const action = body.providerMapAction ?? body.directionsAction;
  await port.openExternal(action.id === 'OPEN_NAVER_MAP' ? action.url : '');
  expect(openNativeNaverMap).toHaveBeenCalledOnce();
  expect(openNativeNaverMap).toHaveBeenCalledWith(expect.objectContaining({action: expect.objectContaining({mode: 'SEARCH'}), name: body.hero.title, address: body.hero.location}));
  expect(Linking.openURL).not.toHaveBeenCalled();
 } finally {controllerHarness.state.presentation = original;}
});

it.runIf(process.env.PINPOP_SHARED_ENRICHMENT_FLOW_INTEGRATION==='1')('connects actual Backend shared facts and photos through the full detail session',async()=>{
 const {readFileSync}=await import('node:fs');const {parseSharedReviewEnrichmentResponse}=await import('@pinpop/shared');const {NativeSharedEnrichmentClient}=await import('../auth/shared-enrichment-client');const {NativeSavedPlaceCardDetailSession}=await import('./saved-place-card-detail-feature');
 const root=decodeURIComponent(new URL('../../../../../../',import.meta.url).pathname);const dir=root+'backend/build/shared-enrichment-flow/';const m=JSON.parse(readFileSync(dir+'manifest.json','utf8'));const actual=(projection:'SUMMARY'|'DETAIL')=>parseSharedReviewEnrichmentResponse(new Uint8Array(readFileSync(dir+'ready-'+projection.toLowerCase()+'.json')),[m.cardId],projection,'https://api.example.test',m.dataEpoch);
 const client=new NativeSharedEnrichmentClient({query:async(_ids,p)=>({kind:'success',value:actual(p)}),refresh:async()=>({kind:'transport'}),image:async(_card,image)=>({kind:'success',value:'data:image/webp;base64,'+globalThis.btoa(Array.from(new Uint8Array(readFileSync(dir+image.id+'.webp')),v=>String.fromCharCode(v)).join(''))})},()=>Date.now());client.setScope('session/'+m.dataEpoch);client.watch([m.cardId],'DETAIL');for(let i=0;i<30;i++)await Promise.resolve();
 try{auth.sharedEnrichment=client;for(const sheet of [undefined]){hooks.reset();let element:any=NativeSavedPlaceCardDetailSession({cardId:m.cardId,initialPrincipalEpoch:7,onClose:()=>{},onOpenArchiveAuth:()=>{},auth:auth as never,sheet:sheet as never});for(let i=0;i<5&&element&&typeof element.type==='function';i++)element=element.type(element.props);expect(screen.props.placeImages[0]?.id).toBe(actual('DETAIL').items[0]!.images[0]!.id);expect(screen.props.details.naverDirect.fields.flatMap((f:any)=>f.values).length).toBeGreaterThan(0);expect(screen.props.placeImagesRevision).toContain(actual('DETAIL').items[0]!.publicationRevision);}}
 finally{hooks.reset();client.setScope(null);auth.sharedEnrichment=null;}
});


it('connects the shared text loading state to full detail and reveals information on completion', async () => {
  const {naverParsed} = await import('../auth/naver-direct-test-fixtures');
  const {NativeSavedPlaceCardDetailSession} = await import('./saved-place-card-detail-feature');
  const parsed = naverParsed();
  let pending = true;
  const item = {enrichment: {graph: {...parsed.enrichment!, policyVersion: 'shared-place-enrichment.v1'}, freshness: parsed.freshness!},
    cacheState: 'FRESH', incarnationId: 'incarnation', publicationRevision: '1'};
  auth.sharedEnrichment = {subscribe: () => () => undefined, version: () => pending ? 1 : 2,
    hasCurrentDetail: () => true, watch: () => () => undefined, photos: () => ({}), informationLoading: () => pending,
    snapshot: () => pending ? {} : {[CARD]: item}};
  const render = () => {
    hooks.beginRender();
    let element: any = NativeSavedPlaceCardDetailSession({cardId: CARD, initialPrincipalEpoch: 7,
      onClose: () => {}, onOpenArchiveAuth: () => {}, auth: auth as never});
    for (let i = 0; i < 5 && element && typeof element.type === 'function'; i++) element = element.type(element.props);
  };
  try {
    render();
    expect(screen.props.informationLoading).toBe(true);
    expect(screen.props.details.naverDirect).toBeNull();
    pending = false; render();
    expect(screen.props.informationLoading).toBe(false);
    expect(screen.props.details.naverDirect.fields.flatMap((field: any) => field.values).length).toBeGreaterThan(0);
  } finally {hooks.reset(); auth.sharedEnrichment = null;}
});

it('waits for current DETAIL and resolved photo reads before presenting the enrichment result', async () => {
  const {NativeSavedPlaceCardDetailSession} = await import('./saved-place-card-detail-feature');
  let item: {cardId: string; cacheState: string; enrichment?: null} =
    {cardId: CARD, cacheState: 'EMPTY'};
  let confirmedPhotoFallback = false;
  let photoUrl: string | undefined;
  auth.enrichmentIntents = {};
  auth.sharedEnrichment = {
    subscribe: () => () => undefined, version: () => 1,
    watch: () => () => undefined, informationLoading: () => false,
    photos: () => photoUrl === undefined ? {} : {[CARD]: {images: [{url: photoUrl}]}},
    snapshot: () => ({[CARD]: item}),
    hasCurrentDetail: () => Object.hasOwn(item, 'enrichment'),
    photoFallbackCardIds: () => confirmedPhotoFallback ? [CARD] : [],
  };
  const renderResult = () => {
    hooks.beginRender();
    let element: any = NativeSavedPlaceCardDetailSession({cardId: CARD, initialPrincipalEpoch: 7,
      onClose: () => {}, onOpenArchiveAuth: () => {}, auth: auth as never});
    for (let i = 0; i < 5 && element && typeof element.type === 'function'; i++) element = element.type(element.props);
    return screen.props.sharedEnrichmentControls.props.detailResult;
  };
  try {
    expect(renderResult()).toBeUndefined();
    confirmedPhotoFallback = true;
    expect(renderResult()).toBeUndefined(); // SUMMARY
    item = {...item, enrichment: null};
    confirmedPhotoFallback = false;
    photoUrl = '';
    expect(renderResult()).toBeUndefined(); // Waiting for bytes
    confirmedPhotoFallback = true;
    photoUrl = undefined;
    expect(renderResult()).toBe('empty');
    confirmedPhotoFallback = false;
    photoUrl = 'data:image/webp;base64,AAAA';
    expect(renderResult()).toBe('available');
  } finally {
    hooks.reset();
    auth.sharedEnrichment = null;
    auth.enrichmentIntents = undefined;
  }
});

it.each(['EMPTY', 'FAILED', 'SKIPPED', 'NOT_COLLECTED'] as const)('only treats a confirmed EMPTY result as no information: %s', async textStatus => {
  const {NativeSavedPlaceCardDetailSession} = await import('./saved-place-card-detail-feature');
  const item = {cardId: CARD, textStatus, textValidity: null, enrichment: null, cacheState: textStatus, incarnationId: 'incarnation', publicationRevision: '1'};
  auth.sharedEnrichment = {subscribe: () => () => undefined, version: () => 1,
    hasCurrentDetail: () => true, watch: () => () => undefined, photos: () => ({}), informationLoading: () => false,
    snapshot: () => ({[CARD]: item})};
  try {
    hooks.reset();
    let element: any = NativeSavedPlaceCardDetailSession({cardId: CARD, initialPrincipalEpoch: 7,
      onClose: () => {}, onOpenArchiveAuth: () => {}, auth: auth as never});
    for (let i = 0; i < 5 && element && typeof element.type === 'function'; i++) element = element.type(element.props);
    expect(screen.props.informationLoading).toBe(false);
    expect(screen.props.informationEmpty).toBe(textStatus === 'EMPTY');
  } finally {hooks.reset(); auth.sharedEnrichment = null;}
});

it('connects selected-post duplicate filtering through the feature for two owners of the same shared graph', async () => {
  const {naverParsed} = await import('../auth/naver-direct-test-fixtures');
  const {NativeSavedPlaceCardDetailSession} = await import('./saved-place-card-detail-feature');
  const value = naverParsed();
  const graph = {...value.enrichment!, policyVersion: 'shared-place-enrichment.v1', description: {
    text: '야외 좌석이 있어요. 창가 좌석도 있어요.', citationIds: [value.enrichment!.citations[0]!.id],
  }};
  const before = JSON.stringify(graph);
  const item = {enrichment: {graph, freshness: value.freshness!}, cacheState: 'FRESH', incarnationId: 'incarnation', publicationRevision: '1'};
  const original = controllerHarness.state.presentation;
  const client = {hasCurrentDetail: () => true, subscribe: () => () => undefined, version: () => 1, watch: () => () => undefined,
    photos: () => ({}), snapshot: () => ({[CARD]: item}), informationLoading: () => false};
  auth.sharedEnrichment = client;
  try {
    for (const [selected, expected] of [['야외 좌석이 있어요.', '창가 좌석도 있어요.'], ['창가 좌석도 있어요.', '야외 좌석이 있어요.']]) {
      hooks.reset();controllerHarness.state.presentation = {sourceInformation: [{summary: selected, keywordLine: null}]};
      let element: any = NativeSavedPlaceCardDetailSession({cardId: CARD, initialPrincipalEpoch: 7, onClose: () => {}, onOpenArchiveAuth: () => {}, auth: auth as never});
      for (let i = 0; i < 5 && element && typeof element.type === 'function'; i++) element = element.type(element.props);
      expect(screen.props.details.naverDirect.description.text).toBe(expected);
      expect(screen.props.details.naverDirect.fields.flatMap((f: any) => f.values).length).toBeGreaterThan(0);
      expect(JSON.stringify(graph)).toBe(before);
    }
  } finally {hooks.reset();controllerHarness.state.presentation = original;auth.sharedEnrichment = null;}
});


it('filters selected-post duplicates on the private Naver path for each selected owner', async () => {
  const {naverParsed} = await import('../auth/naver-direct-test-fixtures');
  const {projectNaverDirectInformation} = await import('./naver-direct-presentation');
  const value = naverParsed();
  const graph = {...value.enrichment!, description: {
    text: '야외 좌석이 있어요. 창가 좌석도 있어요.', citationIds: [value.enrichment!.citations[0]!.id],
  }};
  const raw = projectNaverDirectInformation({...value, enrichment: graph}, Date.parse(value.freshness!.evaluatedAt))!;
  const before = JSON.stringify(raw);
  const original = controllerHarness.state.presentation;
  const details = controllerHarness.details as typeof controllerHarness.details & {naverDirect?: typeof raw};
  const originalInformation = details.naverDirect;
  try {
    details.naverDirect = raw;
    for (const [selected, expected] of [
      ['야외 좌석이 있어요.', '창가 좌석도 있어요.'],
      ['창가 좌석도 있어요.', '야외 좌석이 있어요.'],
      ['야외 좌석이 있어요. 창가 좌석도 있어요.', null],
    ] as const) {
      hooks.reset();controllerHarness.state.presentation = {sourceInformation: [{summary: selected, keywordLine: null}]};
      const {NativeSavedPlaceCardDetailSession} = await import('./saved-place-card-detail-feature');
      let element: any = NativeSavedPlaceCardDetailSession({cardId: CARD, initialPrincipalEpoch: 7, onClose: () => {}, onOpenArchiveAuth: () => {}, auth: auth as never});
      for (let i = 0; i < 5 && element && typeof element.type === 'function'; i++) element = element.type(element.props);
      expect(screen.props.details.naverDirect.description?.text ?? null).toBe(expected);
      expect(screen.props.details.naverDirect.fields).toBe(raw.fields);
      expect(JSON.stringify(raw)).toBe(before);
      if (expected === null) expect(screen.props.details.naverDirect.informationSources.flatMap((source: any) => source.items)).not.toContain('장소 소개');
    }
  } finally {
    hooks.reset();controllerHarness.state.presentation = original;
    if (originalInformation === undefined) delete details.naverDirect; else details.naverDirect = originalInformation;
  }
});

it('uses the current library preview for neutral detail and rejects card/owner/inactive bindings', () => {
  const original = controllerHarness.state.presentation;
  const body = {hero: {media: {kind:'FALLBACK',accessibilityLabel:'대표 이미지 없음'}}};
  const preview = {cardId:CARD,principalEpoch:7,url:'https://cdn.example.test/current-source.jpg'};
  try {
    controllerHarness.state.presentation = body;
    renderFeature({sourcePreview:preview});
    expect(screen.props.state.presentation.hero.media).toMatchObject({kind:'REMOTE',url:preview.url});
    expect(controllerHarness.state.presentation).toBe(body);
    for (const overrides of [
      {sourcePreview:{...preview,cardId:'another-card'}},
      {sourcePreview:{...preview,principalEpoch:8}},
      {sourcePreview:preview,active:false},
    ]) {
      renderFeature(overrides);
      expect(screen.props.state.presentation.hero.media.kind).toBe('FALLBACK');
    }
    auth.currentSavedPlacePrincipalEpoch.mockReturnValue(8);
    renderFeature({sourcePreview:preview});
    expect(screen.props.state.presentation.hero.media.kind).toBe('FALLBACK');
  } finally {controllerHarness.state.presentation = original;}
});
