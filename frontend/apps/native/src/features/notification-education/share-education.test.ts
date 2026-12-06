import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createNotificationEducationController,
  type EducationContext,
} from './education-controller';
import { createNotificationEducationStore } from './education-store';
const flush = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};
const ready: EducationContext = {
  owner: 1,
  signedOut: false,
  authenticated: true,
  sessionReady: true,
  foreground: true,
  supported: true,
  mapAvailable: true,
  reducedMotion: false,
  registration: 'not-determined',
};
async function fixture(shareOnly = false) {
  const store = createNotificationEducationStore({
    getItem: async () => 'pending',
    setItem: vi.fn(async () => {}),
  });
  let resolve!: () => void;
  let reject!: () => void;
  const share = vi.fn(
    () =>
      new Promise<void>((ok, fail) => {
        resolve = ok;
        reject = fail;
      }),
  );
  const permissions = {
    readPushPermission: vi.fn(async () => 'not-determined' as const),
    openSettings: vi.fn(async () => {}),
  };
  const enable = vi.fn();
  const onComplete = vi.fn();
  const cancelShare = vi.fn();
  const model = createNotificationEducationController(store, {
    permissions, enable, share, shareOnly, onComplete, cancelShare,
  });
  model.update(ready);
  model.start();
  await flush();
  return {
    model,
    store,
    permissions,
    enable,
    share,
    onComplete,
    cancelShare,
    resolve: () => resolve(),
    reject: () => reject(),
    id: () => model.getSnapshot().presentation!,
  };
}
afterEach(() => vi.useRealTimers());
describe('share setup before notification education', () => {
  it.each(['dismiss', 'share'] as const)('ends a settings replay after %s without entering notifications', async (action) => {
    const f = await fixture(true);
    const id = f.id();
    if (action === 'share') {
      f.model.requestShare(id);
      f.model.sharePreviewReady(id);
      await flush();
      f.resolve();
    } else f.model.dismiss(id);
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({ visible: false, presentation: null });
    expect(f.onComplete).toHaveBeenCalledOnce();
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    expect(f.permissions.openSettings).not.toHaveBeenCalled();
    expect(f.enable).not.toHaveBeenCalled();
    f.model.update({ ...ready, foreground: false });
    f.model.update(ready);
    expect(f.model.getSnapshot().presentation).toBeNull();
    f.model.stop();
  });
  it('cancels a settings share sheet on close and ignores its late completion', async () => {
    const f = await fixture(true);
    const id = f.id();
    f.model.requestShare(id);
    f.model.sharePreviewReady(id);
    await flush();
    f.model.dismiss(id);
    expect(f.cancelShare).toHaveBeenCalledWith(id);
    f.resolve();
    await flush();
    expect(f.onComplete).toHaveBeenCalledOnce();
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    expect(f.model.getSnapshot().presentation).toBeNull();
    f.model.stop();
  });
  it('waits for compact preview layout and finishes sharing before notification permission work', async () => {
    vi.useFakeTimers();
    const f = await fixture();
    const id = f.id();
    expect(f.model.getSnapshot().step).toBe('share');
    vi.advanceTimersByTime(10000);
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    f.model.enable(id);
    expect(f.enable).not.toHaveBeenCalled();
    f.model.requestShare(id);
    f.model.requestShare(id);
    await flush();
    expect(f.share).not.toHaveBeenCalled();
    f.model.sharePreviewReady(id);
    f.model.sharePreviewReady(id);
    await flush();
    expect(f.share).toHaveBeenCalledOnce();
    f.model.update({ ...ready, foreground: false });
    f.resolve();
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({
      step: 'notification',
      visible: false,
      example: 'processing',
    });
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    f.model.update(ready);
    await flush();
    expect(f.permissions.readPushPermission).toHaveBeenCalledOnce();
    expect(f.store.getSnapshot().marker).toBe('pending');
    vi.advanceTimersByTime(2000);
    expect(f.model.getSnapshot().example).toBe('completed');
    f.model.dismiss(id);
    expect(f.store.getSnapshot().marker).toBe('consumed');
    f.model.stop();
  });
  it('skips sharing while retaining the pending installation marker without opening a system sheet', async () => {
    const f = await fixture();
    f.model.dismiss(f.id());
    await flush();
    expect(f.model.getSnapshot().step).toBe('notification');
    expect(f.share).not.toHaveBeenCalled();
    expect(f.store.getSnapshot().marker).toBe('pending');
    f.model.stop();
  });
  it('offers a retry after a failed sheet, and ignores completion from a previous owner', async () => {
    const f = await fixture();
    const id = f.id();
    f.model.requestShare(id);
    f.model.sharePreviewReady(id);
    await flush();
    f.reject();
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({
      step: 'share',
      sharePhase: 'idle',
      shareError: true,
    });
    f.model.requestShare(id);
    f.model.sharePreviewReady(id);
    await flush();
    f.model.update({ ...ready, owner: 2 });
    f.resolve();
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({
      step: 'share',
      visible: true,
      sharePhase: 'idle',
      shareError: false,
    });
    expect(f.model.getSnapshot().presentation).not.toBe(id);
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    f.model.stop();
  });
  it('does not open a share sheet if the app became inactive before compact preview layout', async () => {
    const f = await fixture();
    const id = f.id();
    f.model.requestShare(id);
    f.model.update({ ...ready, foreground: false });
    f.model.sharePreviewReady(id);
    await flush();
    expect(f.share).not.toHaveBeenCalled();
    f.model.update(ready);
    expect(f.model.getSnapshot()).toMatchObject({
      visible: true,
      step: 'share',
      sharePhase: 'idle',
    });
    f.model.stop();
  });
});
