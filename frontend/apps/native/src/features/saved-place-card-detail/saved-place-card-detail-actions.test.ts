import { describe, expect, it, vi } from 'vitest';
import {
  NativeDetailActionsController,
  type NativeDetailActionsPort,
} from './saved-place-card-detail-actions';
const CARD = '10000000-0000-4000-8000-000000000149';
const value = (favorite = false, revision = 2) =>
  ({
    kind: 'success',
    value: {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: CARD,
      favorite,
      revision,
    },
  }) as const;
const visitValue = (visitCount = 0) =>
  ({
    kind: 'success',
    value: {
      schemaVersion: 'pinpop-saved-place-visit-state.v1',
      executionStatus: 'PENDING',
      visitCount,
      lastVisitedAt: null,
      nextPlannedForDate: null,
      activePlan: null,
    },
  }) as const;
function harness() {
  let epoch = 7;
  const onFavoriteChanged = vi.fn();
  const port: NativeDetailActionsPort = {
    readFavorite: vi.fn(async () => value()),
    writeFavorite: vi.fn(async () => value(true, 3)),
    readVisit: vi.fn(async () => visitValue()),
    currentPrincipalEpoch: () => epoch,
    newIdempotencyKey: vi.fn(async () => '20000000-0000-4000-8000-000000000001'),
    onFavoriteChanged,
  };
  return {
    onFavoriteChanged,
    port,
    controller: new NativeDetailActionsController(CARD, 7, port),
    changePrincipal: () => epoch++,
  };
}
async function flush() {
  for (let n = 0; n < 10; n++) await Promise.resolve();
}
describe('Native map detail private actions', () => {
  it('has zero reads until first expansion and retains one request budget across repeated starts', async () => {
    const { controller, port } = harness();
    expect(port.readFavorite).not.toHaveBeenCalled();
    expect(port.readVisit).not.toHaveBeenCalled();
    controller.start();
    await flush();
    controller.start();
    expect(port.readFavorite).toHaveBeenCalledTimes(1);
    expect(port.readVisit).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().visit).toEqual({ phase: 'ready', value: 0 });
    controller.dispose();
  });
  it('keeps favorite and visit failures independent and retries only the failed resource', async () => {
    const { controller, port } = harness();
    vi.mocked(port.readVisit)
      .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false })
      .mockResolvedValueOnce(visitValue(4));
    controller.start();
    await flush();
    expect(controller.snapshot().favorite.phase).toBe('ready');
    expect(controller.snapshot().visit.phase).toBe('failed');
    controller.retryVisit();
    await flush();
    expect(controller.snapshot().visit).toEqual({ phase: 'ready', value: 4 });
    expect(port.readFavorite).toHaveBeenCalledTimes(1);
    controller.dispose();
  });
  it.each(['unknown', '503'])(
    'freezes the exact revision/key/value after %s and coalesces repeated presses',
    async (kind) => {
      const { controller, port } = harness();
      let finish!: (value: Awaited<ReturnType<NativeDetailActionsPort['writeFavorite']>>) => void;
      vi.mocked(port.writeFavorite).mockImplementationOnce(
        () => new Promise((resolve) => (finish = resolve)),
      );
      controller.start();
      await flush();
      controller.activateFavorite();
      expect(controller.snapshot().favorite).toEqual({ phase: 'saving', value: true });
      controller.activateFavorite();
      await flush();
      expect(port.writeFavorite).toHaveBeenCalledTimes(1);
      finish(
        kind === 'unknown'
          ? { kind: 'transport', outcomeUnknown: true }
          : {
              kind: 'problem',
              problem: { code: 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE' } as never,
            },
      );
      await flush();
      expect(controller.snapshot().favorite).toEqual({ phase: 'unknown', value: false });
      controller.retryFavorite();
      expect(port.readFavorite).toHaveBeenCalledTimes(1);
      controller.activateFavorite();
      await flush();
      expect(vi.mocked(port.writeFavorite).mock.calls[0]?.slice(0, 4)).toEqual(
        vi.mocked(port.writeFavorite).mock.calls[1]?.slice(0, 4),
      );
      expect(port.newIdempotencyKey).toHaveBeenCalledTimes(1);
      expect(controller.snapshot().favorite).toEqual({ phase: 'ready', value: true, revision: 3 });
      controller.dispose();
    },
  );

  it('restores the prior heart when key preparation fails', async () => {
    const { controller, port } = harness();
    vi.mocked(port.newIdempotencyKey).mockRejectedValueOnce(new Error('unavailable'));
    controller.start();
    await flush();
    controller.activateFavorite();
    expect(controller.snapshot().favorite).toEqual({ phase: 'saving', value: true });
    await flush();
    expect(controller.snapshot().favorite).toEqual({ phase: 'ready', value: false, revision: 2 });
    expect(port.writeFavorite).not.toHaveBeenCalled();
    controller.dispose();
  });

  it('re-reads a conflict without issuing a fresh toggle', async () => {
    const { controller, port } = harness();
    vi.mocked(port.writeFavorite).mockResolvedValueOnce({
      kind: 'problem',
      problem: { code: 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT' } as never,
    });
    vi.mocked(port.readFavorite)
      .mockResolvedValueOnce(value())
      .mockResolvedValueOnce(value(true, 8));
    controller.start();
    await flush();
    controller.activateFavorite();
    await flush();
    expect(controller.snapshot().favorite).toEqual({ phase: 'ready', value: true, revision: 8 });
    expect(port.writeFavorite).toHaveBeenCalledTimes(1);
    controller.dispose();
  });
  it('aborts replacement manual retries and ignores responses after close/background/principal change', async () => {
    const { controller, port, changePrincipal } = harness();
    controller.start();
    await flush();
    let complete!: (result: ReturnType<typeof visitValue>) => void;
    vi.mocked(port.readVisit).mockImplementation(
      () => new Promise((resolve) => (complete = resolve)),
    );
    controller.retryVisit();
    const first = vi.mocked(port.readVisit).mock.calls.at(-1)![1];
    controller.retryVisit();
    expect(first.aborted).toBe(true);
    const second = vi.mocked(port.readVisit).mock.calls.at(-1)![1];
    changePrincipal();
    controller.dispose();
    expect(second.aborted).toBe(true);
    complete(visitValue(99));
    await flush();
    expect(controller.snapshot().visit).toEqual({ phase: 'loading' });
    controller.activateFavorite();
    expect(port.writeFavorite).not.toHaveBeenCalled();
  });
  it.each([
    ['unchanged', value(false, 2)],
    ['changed', value(true, 3)],
    ['failed', { kind: 'transport', outcomeUnknown: false } as const],
  ])(
    'invalidates Archive once after an interrupted dispatched mutation and a %s resume read',
    async (_label, resumedRead) => {
      const { controller, onFavoriteChanged, port } = harness();
      let finishWrite!: (
        result: Awaited<ReturnType<NativeDetailActionsPort['writeFavorite']>>,
      ) => void;
      vi.mocked(port.writeFavorite).mockImplementationOnce(
        (_cardId, _revision, _favorite, _key, signal) =>
          new Promise((resolve) => {
            expect(signal.aborted).toBe(false);
            finishWrite = resolve;
          }),
      );
      vi.mocked(port.readFavorite)
        .mockResolvedValueOnce(value())
        .mockResolvedValueOnce(resumedRead);
      controller.start();
      await flush();
      controller.activateFavorite();
      await flush();
      const writeSignal = vi.mocked(port.writeFavorite).mock.calls[0]![4];

      controller.pause();
      expect(writeSignal.aborted).toBe(true);
      expect(onFavoriteChanged).toHaveBeenCalledOnce();
      controller.start();
      await flush();

      expect(port.writeFavorite).toHaveBeenCalledTimes(1);
      expect(port.readFavorite).toHaveBeenCalledTimes(2);
      expect(onFavoriteChanged).toHaveBeenCalledOnce();
      finishWrite(value(true, 3));
      await flush();
      expect(onFavoriteChanged).toHaveBeenCalledOnce();
      controller.dispose();
    },
  );
  it('invalidates Archive once when detail unmounts during a dispatched favorite mutation', async () => {
    const { controller, onFavoriteChanged, port } = harness();
    vi.mocked(port.writeFavorite).mockImplementationOnce(() => new Promise(() => undefined));
    controller.start();
    await flush();
    controller.activateFavorite();
    await flush();

    controller.dispose();
    controller.dispose();

    expect(onFavoriteChanged).toHaveBeenCalledOnce();
    expect(port.writeFavorite).toHaveBeenCalledTimes(1);
  });
});
