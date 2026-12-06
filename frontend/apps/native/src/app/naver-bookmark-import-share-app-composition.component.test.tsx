import { afterEach, expect, it, vi } from 'vitest';
import { hooks } from '../features/auth/place-images-lifecycle-test-support';
import { NaverImportController, type NaverImportPort } from '../features/naver-bookmark-import/import-controller';

const authContext = vi.hoisted(() => ({ value: {} }));

vi.mock('react', async (load) => ({
  ...await load<typeof import('react')>(),
  useEffect: (effect: () => void | (() => void), deps: unknown[]) => hooks.useEffect(effect, deps),
  useLayoutEffect: (effect: () => void | (() => void), deps: unknown[]) => hooks.useEffect(effect, deps),
  useState: (initial: unknown) => hooks.useState(initial),
}));
vi.mock('react-native', () => ({
  AppState: { currentState: 'active', addEventListener: () => ({ remove() {} }) },
  Platform: { OS: 'ios' },
}));
vi.mock('../features/auth', () => ({ useNativeAuth: () => authContext.value }));

import { AppState, Platform } from 'react-native';
import { NaverImportSharedEntry } from '../features/naver-bookmark-import/shared-entry';
import { NaverImportSession } from '../features/naver-bookmark-import/session';

const url = 'https://naver.me/AbCd1234';

function fixture() {
  const preview = vi.fn(async () => ({ kind: 'inactive' as const }));
  const onConsume = vi.fn();
  const onNavigate = vi.fn();
  const controller = new NaverImportController({
    owner: () => ({ principal: 1, dataEpoch: null }), preview, resolve: vi.fn(), save: vi.fn(),
    createKey: vi.fn(), now: Date.now, saved: vi.fn(),
  });
  const props: Parameters<typeof NaverImportSharedEntry>[0] = {
    auth: { notificationPrincipalEpoch: 1, savedPlacePrincipalEpoch: 1, placeProfile: 'NAVER_V1',
      state: { phase: 'authenticated', policyAcceptanceRequired: false } },
    available: true, activation: 1, pending: null, controller, onConsume, onNavigate,
  };
  const render = (changes: Partial<typeof props> = {}) =>
    hooks.render(() => NaverImportSharedEntry({ ...props, ...changes }));
  return { props, render, preview, controller, onConsume, onNavigate };
}

afterEach(() => {
  hooks.reset();
  AppState.currentState = 'active';
});

it('uses the same controller when a queued Android share can enter the foreground', () => {
  Platform.OS = 'android';
  const f = fixture();
  const pending = { url, revision: 2, owner: 1, createdAt: Date.now() };
  AppState.currentState = 'background';
  f.render({ pending });
  expect(f.preview).not.toHaveBeenCalled();
  expect(f.onConsume).not.toHaveBeenCalled();

  AppState.currentState = 'active';
  f.render({ pending, activation: 2 });
  expect(f.preview).toHaveBeenCalledOnce();
  expect(f.preview).toHaveBeenCalledWith(url, expect.any(AbortSignal));
  expect(f.controller.getSnapshot().open).toBe(true);
  expect(f.onConsume).toHaveBeenCalledWith(2);
  expect(f.onNavigate).toHaveBeenCalledOnce();
});

it('drops an Android share from an outgoing owner without previewing it', () => {
  Platform.OS = 'android';
  const f = fixture();
  f.render({ pending: { url, revision: 3, owner: 2, createdAt: Date.now() } });
  expect(f.onConsume).toHaveBeenCalledWith(3);
  expect(f.onNavigate).not.toHaveBeenCalled();
  expect(f.preview).not.toHaveBeenCalled();
});

it.each(['cold', 'foreground'] as const)('opens the same modal once for a ready iOS %s handoff', async (entry) => {
  Platform.OS = 'ios';
  const f = fixture();
  const consume = vi.fn<NonNullable<typeof f.props.auth.consumeNaverImportHandoff>>(async (eligible, present) => {
    expect(eligible()).toBe(true);
    expect(present({ kind: 'ready', url, createdAt: 1, expiresAt: 2 })).toBe(true);
  });
  const auth = { ...f.props.auth, consumeNaverImportHandoff: consume };
  if (entry === 'foreground') {
    AppState.currentState = 'background';
    f.render({ auth });
    expect(consume).not.toHaveBeenCalled();
    AppState.currentState = 'active';
  }
  f.render({ auth, activation: 2 });
  await Promise.resolve();
  expect(f.controller.getSnapshot()).toMatchObject({ open: true, input: url });
  expect(f.preview).toHaveBeenCalledExactlyOnceWith(url, expect.any(AbortSignal));
  expect(f.onNavigate).toHaveBeenCalledOnce();
  f.render({ auth, activation: 3 });
  expect(consume).toHaveBeenCalledOnce();
  expect(f.onNavigate).toHaveBeenCalledOnce();
  expect(f.onConsume).not.toHaveBeenCalled();
});

it('discards a late iOS result after the shared entry becomes unavailable', async () => {
  Platform.OS = 'ios';
  const f = fixture();
  let finish!: () => void;
  let eligible!: () => boolean;
  const consume: NonNullable<typeof f.props.auth.consumeNaverImportHandoff> = (isEligible, present) => {
    eligible = isEligible;
    return new Promise<void>((resolve) => {
      finish = () => { present({ kind: 'ready', url, createdAt: 1, expiresAt: 2 }); resolve(); };
    });
  };
  const auth = { ...f.props.auth, consumeNaverImportHandoff: consume };
  f.render({ auth });
  expect(eligible()).toBe(true);
  f.render({ auth, available: false });
  expect(eligible()).toBe(false);
  finish();
  await Promise.resolve();
  expect(f.onNavigate).not.toHaveBeenCalled();
  expect(f.preview).not.toHaveBeenCalled();
});

it('opens paste instructions for an iOS reshare result without dispatching preview', async () => {
  Platform.OS = 'ios';
  const f = fixture();
  f.render({ auth: { ...f.props.auth, consumeNaverImportHandoff: async (_, present) => { present({ kind: 'reshare' }); } } });
  await Promise.resolve();
  expect(f.controller.getSnapshot()).toMatchObject({
    open: true, input: '', message: expect.stringContaining('다시 공유'),
  });
  expect(f.preview).not.toHaveBeenCalled();
  expect(f.onNavigate).toHaveBeenCalledOnce();
});

it('keeps the frozen UNKNOWN row in the auth shell after leaving and remounting the route', async () => {
  const now = Date.now();
  const epoch = '10000000-0000-4000-8000-000000000001';
  const item = { itemId: 'row', position: 0, name: '합성 장소', address: null,
    eligibility: 'IMPORTABLE', reason: null, itemToken: 'fixture' } as const;
  const save = vi.fn<NaverImportPort['save']>().mockResolvedValue({ kind: 'unobserved' });
  const resolve = vi.fn<NaverImportPort['resolve']>().mockResolvedValue({ kind: 'success', value: {
    state: 'READY', reason: null, dataEpoch: epoch, expiresAt: new Date(now + 60_000).toISOString(),
    saveAuthorizationToken: 'fixture', saveRequest: { saveProof: 'fixture', selectedCandidateIds: ['fixture'], identityChoices: [] },
  } });
  authContext.value = {
    naverImportEnabled: true, currentAccessToken: () => 'fixture', currentSavedPlacePrincipalEpoch: () => 1,
    currentPlaceProjectionContext: () => 'same-owner-projection', placeProjectionContext: 'same-owner-projection',
    currentPlaceDataEpoch: () => epoch, savedPlacePrincipalEpoch: 1, placeDataEpoch: epoch,
    state: { phase: 'authenticated' }, createSavedPlaceLibraryIdempotencyKey: async () => epoch,
    previewNaverImport: async () => ({ kind: 'success', value: {
      schemaVersion: 'naver-bookmark-import.v1', snapshotId: epoch, observedAt: new Date(now).toISOString(),
      expiresAt: new Date(now + 900_000).toISOString(), listTitle: '합성 목록',
      reportedCount: 1, collectedCount: 1, completeness: 'COMPLETE', selectionScope: 'COMPLETE_LIST', reason: null, items: [item],
    } }),
    resolveNaverImport: resolve, saveNaverImport: save,
  };
  const renderRoute = (visible: boolean) => {
    let mounted: NaverImportController | null = null;
    hooks.render(() => NaverImportSession({
      invalidateArchive: vi.fn(),
      children: (session) => { if (visible) mounted = session; return null; },
    }));
    return mounted as NaverImportController | null;
  };
  const initial = renderRoute(true)!;
  initial.open();
  initial.editInput(url);
  await initial.load();
  initial.toggle(item.itemId);
  await initial.save();
  expect(initial.getSnapshot().outcomes[item.itemId]).toBe('UNKNOWN');
  initial.setForeground(false);
  authContext.value = {
    ...authContext.value, savedPlacePrincipalEpoch: 2,
    state: { phase: 'retryable-error', reason: 'refresh' },
  };
  initial.close();
  expect(renderRoute(false)).toBeNull();
  initial.setForeground(true);
  authContext.value = { ...authContext.value, state: { phase: 'authenticated' } };
  const remounted = renderRoute(true)!;
  expect(remounted).toBe(initial);
  expect(remounted.open(url)).toBe(false);
  expect(remounted.open()).toBe(true);
  await remounted.save();
  expect(resolve).toHaveBeenCalledOnce();
  expect(save.mock.calls[1]?.[0]).toEqual(save.mock.calls[0]?.[0]);
});
