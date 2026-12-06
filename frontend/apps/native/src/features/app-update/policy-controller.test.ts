import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  parseClientReleasePolicy,
  IOS_APP_STORE_URL,
  type ClientReleasePolicy,
} from '@pinpop/shared';
import { UpdatePolicyController, type UpdatePolicyPorts } from './policy-controller';
const p = (patch: Partial<ClientReleasePolicy> = {}) =>
  parseClientReleasePolicy({
    schemaVersion: 1,
    platform: 'IOS',
    enabled: true,
    revision: 1,
    minimumSupportedVersion: '1.0.5',
    recommendedVersion: '1.0.5',
    storeUrl: IOS_APP_STORE_URL,
    ...patch,
  })!;
let controller: UpdatePolicyController;
let ports: UpdatePolicyPorts;
const settle = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};
beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(100_000);
  ports = {
    platform: 'ios',
    installedVersion: '1.0.4',
    request: vi.fn(async () => p()),
    monotonic: () => Date.now(),
    wallClock: Date.now,
    storage: { read: vi.fn(async () => null), write: vi.fn(async () => {}) },
    diagnostic: vi.fn(),
  };
});
afterEach(() => {
  controller?.dispose();
  vi.useRealTimers();
});
function start(overrides: Partial<UpdatePolicyPorts> = {}) {
  ports = { ...ports, ...overrides };
  controller = new UpdatePolicyController(ports);
  controller.start();
  return controller;
}
describe('iOS update policy process lifecycle', () => {
  it('does not mount on cold start; fails open in two seconds without auth side effects', async () => {
    start({ request: vi.fn(() => new Promise<ClientReleasePolicy>(() => {})) });
    expect(controller.snapshot().productMounted).toBe(false);
    await vi.advanceTimersByTimeAsync(1999);
    expect(controller.blocked()).toBe(true);
    await vi.advanceTimersByTimeAsync(1);
    expect(controller.snapshot()).toMatchObject({
      checking: false,
      decision: 'allowed',
      productMounted: true,
    });
    expect(ports.request).toHaveBeenCalledOnce();
    expect(ports.diagnostic).toHaveBeenCalledWith('timeout');
  });
  it('keeps normal foreground input and mounted state until a valid required reply arrives', async () => {
    start({ request: vi.fn(async () => p({ enabled: false, revision: 0 })) });
    await settle();
    let complete!: (p: ClientReleasePolicy) => void;
    vi.mocked(ports.request).mockImplementation(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    );
    await vi.advanceTimersByTimeAsync(60_000);
    controller.setForeground(true);
    await settle();
    expect(controller.snapshot()).toMatchObject({
      checking: false,
      decision: 'allowed',
      productMounted: true,
    });
    complete(p());
    await settle();
    expect(controller.snapshot()).toMatchObject({ decision: 'required', productMounted: true });
  });
  it('preserves fresh required through errors and stale/conflicting revisions, without extending TTL', async () => {
    start();
    await settle();
    expect(controller.snapshot().decision).toBe('required');
    vi.mocked(ports.request).mockRejectedValue(new Error('offline'));
    await vi.advanceTimersByTimeAsync(100_000);
    await controller.retry();
    expect(controller.snapshot().decision).toBe('required');
    vi.mocked(ports.request).mockResolvedValue(p({ enabled: false }));
    await controller.retry();
    expect(controller.snapshot().decision).toBe('required');
    vi.mocked(ports.request).mockResolvedValue(p({ enabled: false, revision: 0 }));
    await controller.retry();
    vi.mocked(ports.request).mockRejectedValue(new Error('offline'));
    await vi.advanceTimersByTimeAsync(200_000);
    expect(controller.snapshot().decision).toBe('allowed');
    expect(ports.diagnostic).toHaveBeenCalledWith('stale_revision');
  });
  it('expiry grants only one bounded refresh; repeated foreground does not restart it', async () => {
    start();
    await settle();
    vi.mocked(ports.request).mockImplementation(() => new Promise<ClientReleasePolicy>(() => {}));
    controller.setForeground(false);
    await vi.advanceTimersByTimeAsync(300_000);
    expect(ports.request).toHaveBeenCalledTimes(1);
    controller.setForeground(true);
    await settle();
    expect(controller.blocked()).toBe(true);
    await vi.advanceTimersByTimeAsync(1500);
    controller.setForeground(false);
    controller.setForeground(true);
    void controller.retry();
    await vi.advanceTimersByTimeAsync(500);
    expect(controller.blocked()).toBe(false);
    expect(ports.request).toHaveBeenCalledTimes(2);
  });
  it('higher revision OFF/lower threshold unlocks and lower revisions cannot re-lock after expiry', async () => {
    start();
    await settle();
    vi.mocked(ports.request).mockResolvedValue(p({ enabled: false, revision: 2 }));
    await controller.retry();
    expect(controller.blocked()).toBe(false);
    await vi.advanceTimersByTimeAsync(300_001);
    vi.mocked(ports.request).mockResolvedValue(p());
    await controller.retry();
    expect(controller.blocked()).toBe(false);
    vi.mocked(ports.request).mockResolvedValue(
      p({ revision: 3, minimumSupportedVersion: '1.0.3' }),
    );
    await controller.retry();
    expect(controller.snapshot().decision).toBe('recommended');
  });
  it('canonical same revision refreshes TTL ignoring extra fields/order', async () => {
    start();
    await settle();
    await vi.advanceTimersByTimeAsync(200_000);
    vi.mocked(ports.request).mockResolvedValue({ ...p(), unknown: 1 } as ClientReleasePolicy);
    await controller.retry();
    await vi.advanceTimersByTimeAsync(100_001);
    expect(controller.blocked()).toBe(true);
    expect(ports.request).toHaveBeenCalledTimes(2);
  });
  it('dismisses only the installed/recommended pair for 24h; required overrides', async () => {
    start({ request: vi.fn(async () => p({ minimumSupportedVersion: '1.0.3' })) });
    await settle();
    controller.dismiss();
    expect(controller.snapshot().prompt).toBe('allowed');
    expect(ports.storage.write).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(86_400_000);
    await controller.retry();
    expect(controller.snapshot().prompt).toBe('recommended');
    controller.dismiss();
    vi.mocked(ports.request).mockResolvedValue(p({ revision: 2 }));
    await controller.retry();
    expect(controller.snapshot().prompt).toBe('required');
  });
  it('waits for the saved dismissal within the original cold-start deadline without a prompt flash', async () => {
    let restore!: (raw: string) => void;
    start({
      request: vi.fn(async () => p({ minimumSupportedVersion: '1.0.3' })),
      storage: {
        ...ports.storage,
        read: () =>
          new Promise((resolve) => {
            restore = resolve;
          }),
      },
    });
    const prompts: string[] = [];
    controller.subscribe(() => prompts.push(controller.snapshot().prompt));
    await settle();
    expect(controller.snapshot().checking).toBe(true);
    await vi.advanceTimersByTimeAsync(1000);
    restore(
      JSON.stringify({
        installedVersion: '1.0.4',
        recommendedVersion: '1.0.5',
        dismissedAt: 100_000,
      }),
    );
    await settle();
    expect(controller.snapshot()).toMatchObject({ checking: false, prompt: 'allowed' });
    expect(prompts).not.toContain('recommended');
  });
  it('a hanging dismissal store cannot extend the two-second cold-start deadline', async () => {
    start({
      request: vi.fn(async () => p({ minimumSupportedVersion: '1.0.3' })),
      storage: { ...ports.storage, read: () => new Promise(() => {}) },
    });
    await vi.advanceTimersByTimeAsync(2000);
    expect(controller.snapshot().checking).toBe(false);
    expect(controller.snapshot().productMounted).toBe(true);
  });
  it('future dismissal and unreadable storage do not hide; store return bypasses cooldown and coalesces', async () => {
    start({
      request: vi.fn(async () => p({ minimumSupportedVersion: '1.0.3' })),
      storage: {
        ...ports.storage,
        read: async () =>
          JSON.stringify({
            installedVersion: '1.0.4',
            recommendedVersion: '1.0.5',
            dismissedAt: 200_000,
          }),
      },
    });
    await settle();
    expect(controller.snapshot().prompt).toBe('recommended');
    controller.setForeground(true);
    await settle();
    expect(ports.request).toHaveBeenCalledTimes(1);
    controller.willOpenStore();
    controller.setForeground(false);
    controller.setForeground(true);
    void controller.retry();
    await settle();
    expect(ports.request).toHaveBeenCalledTimes(2);
  });
  it.each([{ platform: 'android' }, { installedVersion: null }, { installedVersion: '1.0.0+13' }])(
    'makes zero requests for %j',
    async (override) => {
      start(override);
      controller.setForeground(true);
      await controller.retry();
      expect(ports.request).not.toHaveBeenCalled();
      expect(controller.blocked()).toBe(false);
    },
  );
});
