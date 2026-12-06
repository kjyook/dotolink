import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NativeCourseMutationResult } from '../auth';

const hooks = vi.hoisted(() => {
  type Effect = { deps?: readonly unknown[]; cleanup?: () => void };
  const states: unknown[] = [], effects: Effect[] = [], pending: Array<() => void> = [];
  let si = 0, ei = 0;
  const same = (a?: readonly unknown[], b?: readonly unknown[]) => a !== undefined && b !== undefined && a.length === b.length && a.every((v, i) => v === b[i]);
  const useState = <T>(initial: T | (() => T)) => {
    const i = si++; if (!(i in states)) states[i] = typeof initial === 'function' ? (initial as () => T)() : initial;
    return [states[i] as T, (next: T) => { states[i] = next; }] as const;
  };
  return {
    begin: () => { si = ei = 0; },
    flush: () => { while (pending.length) pending.shift()!(); },
    reset: () => { effects.forEach((e) => e.cleanup?.()); states.length = effects.length = pending.length = 0; si = ei = 0; },
    useState,
    useRef<T>(initial: T) { return useState(() => ({ current: initial }))[0]; },
    useMemo<T>(factory: () => T) { return factory(); },
    useSyncExternalStore(_subscribe: unknown, snapshot: () => unknown) { return snapshot(); },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const i = ei++; if (same(effects[i]?.deps, deps)) return;
      pending.push(() => { effects[i]?.cleanup?.(); const cleanup = effect(); effects[i] = { deps, cleanup: typeof cleanup === 'function' ? cleanup : undefined }; });
    },
  };
});
const auth = vi.hoisted(() => ({ current: {} as Record<string, unknown> }));
vi.mock('react', async (original) => ({ ...(await original<typeof import('react')>()), ...hooks }));
vi.mock('../auth', async () => ({ ...(await import('../auth/course-schedule-request/contract')), ...(await import('../auth/recommendation-request/contract')), ...(await import('../auth/recommendation-preference-request/contract')), useNativeAuth: () => auth.current }));
import { useNativeCourseFlow } from './use-native-course-flow';
import { CARD_IDS, COURSE_ID, NOW, nativeCourseFixture, tick } from './course-test-fixtures';

function fixture() {
  const s = nativeCourseFixture();
  auth.current = {
    currentCourseOwnerGeneration: () => s.store.owner, savedPlaceRuntimeActive: true, savedPlaceLibraryAuthMode: 'authenticated',
    requestSavedPlaceCourse: s.read,
    mutateSavedPlaceCourse: (snapshot: Parameters<typeof s.mutate>[0], signal: AbortSignal, onDispatched?: () => void) => { onDispatched?.(); return s.mutate(snapshot, signal); },
    createCourseMutationKey: s.key, currentSavedPlacePrincipalEpoch: () => s.store.owner,
    refreshSavedPlaceSession: vi.fn(async () => 'completed'), reloadSavedPlaceSession: vi.fn(async () => 'completed'),
    requestSavedPlaceLibrary: (query: Parameters<typeof s.library>[0], _reload: boolean, signal: AbortSignal) => s.library(query, signal),
  };
  const render = (visible: boolean, flush = true, selected = visible) => { hooks.begin(); const result = useNativeCourseFlow({ visible, selected }); if (flush) hooks.flush(); return result; };
  return { ...s, render };
}
beforeEach(() => { hooks.reset(); vi.spyOn(Date, 'now').mockReturnValue(NOW); });
afterEach(() => { hooks.reset(); vi.restoreAllMocks(); });

describe('Root-retained Native flow actual hook boundary', () => {
  it('keeps raw fields and stable controller across tab visibility and SAME foreground, with no hidden requests', async () => {
    const s = fixture(); let flow = s.render(true); await tick(); flow.controller.createCourse(); await tick();
    flow.controller.togglePlace(CARD_IDS[0]); flow.controller.showOrder(); flow.controller.setCourseName('  화면 왕복 원문  ');
    const first = flow.controller, draft = first.getSnapshot().courseDraft;
    auth.current.savedPlaceRuntimeActive = false;
    flow = s.render(false); await tick(); const count = s.read.mock.calls.length;
    expect(flow.controller).toBe(first); expect(first.getSnapshot().courseDraft).toEqual(draft);
    flow = s.render(false); await tick(); expect(s.read).toHaveBeenCalledTimes(count);
    auth.current.savedPlaceRuntimeActive = true; flow = s.render(true); await tick();
    expect(flow.controller).toBe(first); expect(flow.controller.getSnapshot().courseDraft).toEqual(draft);
    expect(s.render(true).state.courseDraft!.name).toBe('  화면 왕복 원문  ');
  });

  it.each(['calendar', 'courses'] as const)('preserves %s tab and selected week through a retained surface, then resets only after route reentry', async (tab) => {
    const s = fixture(); const flow = s.render(true); await tick();
    flow.controller.selectDate('2026-10-18'); flow.controller.setTab(tab); await tick();
    s.render(false, true, true); await tick(); const calls = s.read.mock.calls.length;
    s.render(false, true, true); await tick(); expect(s.read).toHaveBeenCalledTimes(calls);
    s.render(true, true, true); await tick();
    expect(flow.controller.getSnapshot()).toMatchObject({ tab, selectedDate: '2026-10-18' });
    s.render(false, true, false); s.render(true, true, true); await tick();
    expect(flow.controller.getSnapshot()).toMatchObject({ tab: 'calendar', selectedDate: '2026-10-04' });
  });

  it('masks previous-owner drafts and private cache during render before the owner-reset effect runs', async () => {
    const s = fixture(); let flow = s.render(true); await tick();
    await flow.controller.loadCourse(COURSE_ID); flow.controller.editCourse(COURSE_ID); flow.controller.setCourseName('다른 사용자 비공개');
    expect(flow.controller.getSnapshot().courses).not.toHaveLength(0);
    s.store.owner = 2;
    flow = s.render(true, false);
    expect(flow.state.ownerGeneration).toBe(2);
    expect(flow.state.courseDraft).toBeNull();
    expect(flow.state.courses).toEqual([]);
    expect(flow.state.courseDetails).toEqual({});
    expect(flow.state.previews).toEqual({});
    expect(flow.state.operation.snapshot).toBeNull();
    hooks.flush(); await tick();
    expect(flow.controller.getSnapshot().courseDraft).toBeNull();
  });

  it('keeps unknown original request on same-owner suspension, and clears retry authority immediately for a replacement owner', async () => {
    const s = fixture(); let flow = s.render(true); await tick();
    await flow.controller.loadCourse(COURSE_ID); flow.controller.editCourse(COURSE_ID); flow.controller.setCourseName('보관할 입력');
    let resolve!: (result: NativeCourseMutationResult) => void;
    s.mutate.mockImplementationOnce(() => new Promise((done) => { resolve = done; }));
    const write = flow.controller.saveCourse(); await tick();
    const original = flow.controller.getSnapshot().operation.snapshot;
    auth.current.savedPlaceRuntimeActive = false; flow = s.render(false);
    expect(flow.controller.getSnapshot().operation.phase).toBe('unknown');
    expect(flow.controller.getSnapshot().operation.snapshot).toBe(original);
    auth.current.savedPlaceRuntimeActive = true; flow = s.render(true); await tick();
    expect(flow.controller.getSnapshot().courseDraft!.name).toBe('보관할 입력');
    expect(s.mutate).toHaveBeenCalledOnce();
    s.store.owner = 2; flow = s.render(true, false);
    expect(flow.state.courseDraft).toBeNull(); expect(flow.state.operation.snapshot).toBeNull();
    hooks.flush();
    resolve({ kind: 'transport', reason: 'network', outcomeUnknown: true }); await write;
    expect(flow.controller.getSnapshot().operation.phase).toBe('idle');
    await flow.controller.retryMutation(); expect(s.mutate).toHaveBeenCalledOnce();
  });

  it('fences a dispatched private read when Auth changes before its response and before effect cleanup', async () => {
    const s = fixture(); let flow = s.render(true); await tick();
    let resolve!: (value: Awaited<ReturnType<typeof s.read>>) => void;
    s.read.mockImplementationOnce(() => new Promise((done) => { resolve = done; }));
    const cached = flow.controller.getSnapshot().courseDetails;
    const reading = flow.controller.loadCourse(COURSE_ID);
    s.store.owner = 2;
    flow = s.render(true, false);
    resolve({ kind: 'success', value: { ...s.store.course, name: '늦은 응답', revision: 2 } }); await reading;
    expect(flow.state.courseDetails).toEqual({});
    expect(flow.controller.getSnapshot().courseDetails).toBe(cached);
    hooks.flush();
    expect(flow.controller.getSnapshot().courseDetails).toEqual({});
  });
  it('keeps a pre-dispatch refresh wait editable after suspension while preserving the raw draft', async () => {
    const s = fixture(); const flow = s.render(true); await tick();
    await flow.controller.loadCourse(COURSE_ID); flow.controller.editCourse(COURSE_ID); flow.controller.setCourseName('  전송 전 원문  ');
    let finish!: (value: NativeCourseMutationResult) => void;
    auth.current.mutateSavedPlaceCourse = (_snapshot: unknown, _signal: AbortSignal, _onDispatched: () => void) =>
      new Promise<NativeCourseMutationResult>((resolve) => { finish = resolve; });
    const draft = flow.controller.getSnapshot().courseDraft;
    const work = flow.controller.saveCourse(); await tick();
    expect(flow.controller.getSnapshot().operation.phase).toBe('pending');
    s.render(false); await tick();
    expect(flow.controller.getSnapshot()).toMatchObject({ courseDraft: draft, operation: { phase: 'idle', snapshot: null } });
    finish({ kind: 'transport', reason: 'unavailable', outcomeUnknown: false }); await work;
    s.render(true); await tick();
    expect(flow.controller.isLocked()).toBe(false); flow.controller.setCourseName('계속 편집');
    expect(flow.controller.getSnapshot().courseDraft!.name).toBe('계속 편집');
    expect(s.mutate).not.toHaveBeenCalled();
  });

  it.each(['refresh', 'reload-session'] as const)('recovers picker Auth with %s and replays the exact query once without changing selected input', async (operation) => {
    const s = fixture(); const flow = s.render(true); await tick(); flow.controller.createCourse(); await tick();
    flow.controller.togglePlace(CARD_IDS[0]); flow.controller.setCourseName('보존할 코스');
    const draft = flow.controller.getSnapshot().courseDraft;
    const value = await s.library({ q: '', category: 'ALL', limit: 20 }, new AbortController().signal);
    const request = vi.fn(async (_query: unknown, recovered: boolean, _signal: AbortSignal) => recovered ? value :
      { kind: 'auth', projection: { result: 'auto-auth-once', operation, cleanup: 'none', replayExactQueryOnSuccess: true, maxAttempts: 1 } });
    auth.current.requestSavedPlaceLibrary = request;
    flow.controller.setSearch('새 검색'); await flow.controller.loadLibrary();
    expect(request).toHaveBeenCalledTimes(2);
    const first = request.mock.calls[0]!, replay = request.mock.calls[1]!;
    expect(first[0]).toEqual({ q: '새 검색', category: 'ALL', limit: 20 });
    expect(replay).toEqual([first[0], true, first[2]]);
    expect(auth.current[operation === 'refresh' ? 'refreshSavedPlaceSession' : 'reloadSavedPlaceSession']).toHaveBeenCalledExactlyOnceWith(s.store.owner);
    expect(flow.controller.getSnapshot().courseDraft).toEqual(draft);
    expect(flow.controller.getSnapshot().reads.library).toBe('ready');
  });

  it('does not repeat automatic picker recovery after the replay is also rejected', async () => {
    const s = fixture(); const flow = s.render(true); await tick(); flow.controller.createCourse(); await tick();
    const request = vi.fn(async () => ({ kind: 'auth', projection: { result: 'auto-auth-once', operation: 'refresh', cleanup: 'none', replayExactQueryOnSuccess: true, maxAttempts: 1 } }));
    auth.current.requestSavedPlaceLibrary = request;
    await flow.controller.loadLibrary();
    expect(request).toHaveBeenCalledTimes(2); expect(auth.current.refreshSavedPlaceSession).toHaveBeenCalledOnce();
    expect(flow.controller.getSnapshot().reads.library).toBe('error');
  });

  it.each(['failure', 'owner', 'hidden'] as const)('does not replay the picker after Auth recovery %s', async (outcome) => {
    const s = fixture(); const flow = s.render(true); await tick(); flow.controller.createCourse(); await tick();
    flow.controller.togglePlace(CARD_IDS[0]); const draft = flow.controller.getSnapshot().courseDraft;
    let finish!: (result: string) => void;
    auth.current.refreshSavedPlaceSession = vi.fn(() => new Promise<string>((resolve) => { finish = resolve; }));
    const request = vi.fn(async () => ({ kind: 'auth', projection: { result: 'auto-auth-once', operation: 'refresh', cleanup: 'none', replayExactQueryOnSuccess: true, maxAttempts: 1 } }));
    auth.current.requestSavedPlaceLibrary = request;
    const loading = flow.controller.loadLibrary(); await tick();
    if (outcome === 'owner') { s.store.owner = 2; s.render(true); }
    if (outcome === 'hidden') s.render(false);
    finish(outcome === 'failure' ? 'failed' : 'completed'); await loading;
    expect(request).toHaveBeenCalledOnce();
    if (outcome === 'owner') expect(flow.controller.getSnapshot().courseDraft).toBeNull();
    else expect(flow.controller.getSnapshot().courseDraft).toEqual(draft);
  });

});
