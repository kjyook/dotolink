import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativeLocationVisitSession, type LocationVisitPort } from './location-visit-controller';
const card = '00000000-0000-4000-8000-000000000001';
const location = {
  latitude: 37,
  longitude: 127,
  accuracyMeters: 12,
  capturedAt: '2026-10-06T01:00:00.000Z',
};
const state = {
  schemaVersion: 'pinpop-saved-place-visit-state.v2' as const,
  executionStatus: 'PENDING' as const,
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  activePlan: null,
  visitDay: '2026-10-06',
  todayRecorded: false,
  nextEligibleAt: null,
  canRequestLocationVisit: true,
};
const flush = async () => {
  for (let i = 0; i < 5; i++) await Promise.resolve();
};
function setup() {
  let epoch = 1;
  const p: LocationVisitPort = {
    currentEpoch: () => epoch,
    newKey: vi.fn(async () => card),
    read: vi.fn(async () => ({ kind: 'success' as const, value: state })),
    request: vi.fn(async () => ({ kind: 'transport' as const })),
    acquire: vi.fn(async () => ({ kind: 'success' as const, location })),
    settings: vi.fn(),
    changed: vi.fn(),
  };
  const session = new NativeLocationVisitSession(1, p);
  const r = session.forCard(card);
  r.activate(true);
  return { p, session, r, owner: (x: number) => (epoch = x) };
}
afterEach(() => vi.useRealTimers());
describe('location visit owner session', () => {
  it('rechecks once at next KST midnight while foreground and never samples/posts automatically', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-10-06T14:59:59Z'));
    const { p, r, session } = setup();
    vi.mocked(p.read).mockResolvedValueOnce({
      kind: 'success',
      value: {
        ...state,
        executionStatus: 'VISITED',
        visitCount: 2,
        lastVisitedAt: '2026-10-06T01:00:00.000000Z',
        todayRecorded: true,
        nextEligibleAt: '2026-10-06T15:00:00.000000Z',
        canRequestLocationVisit: false,
      },
    });
    await r.refresh();
    vi.mocked(p.read).mockResolvedValue({
      kind: 'success',
      value: { ...state, visitDay: '2026-10-07' },
    });
    const before = vi.mocked(p.read).mock.calls.length;
    await vi.advanceTimersByTimeAsync(1000);
    expect(p.read).toHaveBeenCalledTimes(before + 1);
    expect(r.snapshot().visitState?.todayRecorded).toBe(false);
    expect(p.acquire).not.toHaveBeenCalled();
    expect(p.request).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(60000);
    expect(p.read).toHaveBeenCalledTimes(before + 1);
    session.dispose();
  });
  it('does not run a boundary timer in background and return reads before a new explicit stamp', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-10-06T14:59:59Z'));
    const { p, r, session } = setup();
    await flush();
    vi.mocked(p.read).mockResolvedValue({
      kind: 'success',
      value: {
        ...state,
        executionStatus: 'VISITED',
        visitCount: 2,
        lastVisitedAt: '2026-10-06T01:00:00.000000Z',
        todayRecorded: true,
        nextEligibleAt: '2026-10-06T15:00:00.000000Z',
        canRequestLocationVisit: false,
      },
    });
    await r.refresh();
    const before = vi.mocked(p.read).mock.calls.length;
    r.activate(false);
    await vi.advanceTimersByTimeAsync(10000);
    expect(p.read).toHaveBeenCalledTimes(before);
    vi.mocked(p.read).mockResolvedValue({
      kind: 'success',
      value: { ...state, visitDay: '2026-10-07' },
    });
    r.activate(true);
    await flush();
    expect(p.read).toHaveBeenCalledTimes(before + 1);
    expect(p.request).not.toHaveBeenCalled();
    session.dispose();
  });
  it('read-first on restart and foreground, never writes without explicit confirmation', async () => {
    const { p, r } = setup();
    await flush();
    expect(r.snapshot().readPhase).toBe('ready');
    expect(p.acquire).not.toHaveBeenCalled();
    expect(p.request).not.toHaveBeenCalled();
    r.activate(false);
    r.activate(true);
    await flush();
    expect(p.read).toHaveBeenCalledTimes(2);
    expect(p.request).not.toHaveBeenCalled();
  });
  it('unknown replay retains exactly one key and body across view changes and performs no second sample', async () => {
    const { p, r } = setup();
    await flush();
    await r.record();
    expect(r.snapshot().phase).toBe('retry');
    r.activate(false);
    r.activate(true);
    await flush();
    await r.record();
    const calls = vi.mocked(p.request).mock.calls;
    expect(calls[1]!.slice(0, 3)).toEqual(calls[0]!.slice(0, 3));
    expect(p.newKey).toHaveBeenCalledTimes(1);
    expect(p.acquire).toHaveBeenCalledTimes(1);
  });
  it('today complete reports duplicate before location and unavailable state remains distinct from zero', async () => {
    const { p, r } = setup();
    vi.mocked(p.read).mockResolvedValue({
      kind: 'success' as const,
      value: {
        ...state,
        executionStatus: 'VISITED',
        visitCount: 2,
        lastVisitedAt: '2026-10-06T01:00:00.000000Z',
        todayRecorded: true,
        nextEligibleAt: '2026-10-06T15:00:00.000000Z',
        canRequestLocationVisit: false,
      },
    });
    await r.refresh();
    await r.record();
    expect(p.acquire).not.toHaveBeenCalled();
    expect(r.snapshot().message).toContain('오늘은 이미');
    vi.mocked(p.read).mockResolvedValue({ kind: 'transport' as const });
    await r.refresh();
    expect(r.snapshot().readPhase).toBe('failed');
    expect(r.snapshot().visitState?.visitCount).toBe(2);
  });
  it.each([
    ['app-off', 'app'],
    ['os-denied', 'os'],
  ] as const)('routes %s to %s settings, return only reads', async (reason, target) => {
    const { p, r } = setup();
    await flush();
    vi.mocked(p.acquire).mockResolvedValue({ kind: 'failure', reason });
    await r.record();
    await r.openSettings();
    expect(p.settings).toHaveBeenCalledWith(target);
    r.activate(false);
    r.activate(true);
    await flush();
    expect(p.acquire).toHaveBeenCalledTimes(1);
    expect(p.request).not.toHaveBeenCalled();
  });
  it.each(['throw', 'reject', 'no-transition'])(
    'keeps explicit stamp retry available after settings handoff %s',
    async (outcome) => {
      const { p, r, session } = setup();
      await flush();
      vi.mocked(p.acquire).mockResolvedValueOnce({ kind: 'failure', reason: 'os-denied' });
      await r.record();
      vi.mocked(p.settings).mockImplementationOnce(() => {
        if (outcome === 'throw') throw new Error('Cannot open settings');
        return outcome === 'reject'
          ? Promise.reject(new Error('Cannot open settings'))
          : Promise.resolve();
      });
      await r.openSettings();
      expect(p.acquire).toHaveBeenCalledTimes(1);
      expect(p.request).not.toHaveBeenCalled();
      if (outcome !== 'no-transition') {
        expect(r.snapshot().message).toBe('설정을 열지 못했어요. 다시 시도해 주세요.');
        expect(r.snapshot().settingsTarget).toBe('os');
      }
      await r.record();
      expect(p.acquire).toHaveBeenCalledTimes(2);
      expect(p.request).toHaveBeenCalledOnce();
      session.dispose();
    },
  );
  it('does not revive or publish a failed settings handoff after owner/background changes', async () => {
    const { p, r, session, owner } = setup();
    await flush();
    vi.mocked(p.acquire).mockResolvedValueOnce({ kind: 'failure', reason: 'os-denied' });
    await r.record();
    let reject!: (error: Error) => void;
    vi.mocked(p.settings).mockImplementationOnce(
      () => new Promise<void>((_, fail) => (reject = fail)),
    );
    const opening = r.openSettings();
    r.activate(false);
    owner(2);
    const before = r.snapshot();
    reject(new Error('Cannot open settings'));
    await opening;
    expect(r.snapshot()).toBe(before);
    await r.record();
    expect(p.acquire).toHaveBeenCalledTimes(1);
    expect(p.request).not.toHaveBeenCalled();
    session.dispose();
  });
  it('fresh server outside/stale/inaccurate failures release receipt for a new explicit fix', async () => {
    const { p, r } = setup();
    await flush();
    vi.mocked(p.request).mockResolvedValue({
      kind: 'problem',
      problem: { code: 'VISIT_OUTSIDE_RADIUS', status: 422, retryable: false },
    });
    await r.record();
    expect(r.snapshot().message).toContain('200m');
    await flush();
    await r.record();
    expect(p.acquire).toHaveBeenCalledTimes(2);
  });
  it('duplicate taps and owner changes cannot publish or notify a late success', async () => {
    const { p, r, owner } = setup();
    await flush();
    let resolve!: Function;
    vi.mocked(p.acquire).mockImplementation(() => new Promise((res) => (resolve = res)));
    const pending = r.record();
    await r.record();
    expect(p.acquire).toHaveBeenCalledTimes(1);
    owner(2);
    resolve({ kind: 'success' as const, location });
    await pending;
    expect(p.request).not.toHaveBeenCalled();
    expect(p.changed).not.toHaveBeenCalled();
  });
});
