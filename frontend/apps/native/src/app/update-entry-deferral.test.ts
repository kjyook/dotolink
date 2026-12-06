vi.mock('../features/share-intent/expo-sharing-port', () => ({}));
import { expect, it, vi } from 'vitest';
import { UpdateEntryDeferral, deferShareLinks } from './update-entry-deferral';
import type { UpdatePolicyController } from '../features/app-update';
it('defers only routing; bounded newest entry revalidates owner/profile/epoch and expiry', () => {
  let blocked = true,
    identity = 'owner/profile/epoch',
    now = 0,
    calls = 0;
  const queue = new UpdateEntryDeferral(
    { blocked: () => blocked } as UpdatePolicyController,
    () => now,
  );
  const captured = identity;
  queue.route(
    'share',
    () => identity === captured,
    () => calls++,
  );
  queue.flush();
  expect(calls).toBe(0);
  identity = 'new-owner/profile/epoch';
  blocked = false;
  queue.flush();
  expect(calls).toBe(0);
  blocked = true;
  queue.route(
    'auth',
    () => true,
    () => calls++,
  );
  now = 900_000;
  blocked = false;
  queue.flush();
  expect(calls).toBe(0);
  blocked = true;
  for (let i = 0; i < 100; i++)
    queue.route(
      'notification',
      () => true,
      () => {
        calls = i;
      },
    );
  blocked = false;
  queue.flush();
  expect(calls).toBe(99);
});

it('OAuth callbacks do not overwrite a deferred sharing entry', async () => {
  let blocked = true,
    receive!: (event: { url: string }) => void;
  const seen: string[] = [];
  const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
  const source = deferShareLinks(
    {
      addEventListener: (_, fn) => {
        receive = fn;
        return { remove() {} };
      },
      getInitialURL: async () => null,
    },
    queue,
    () => 'owner',
  );
  source.addEventListener('url', (event) => seen.push(event.url));
  receive({ url: 'pinpop://expo-sharing' });
  receive({ url: 'pinpop://oauth/callback' });
  expect(seen).toEqual(['pinpop://oauth/callback']);
  blocked = false;
  queue.flush();
  expect(seen).toEqual(['pinpop://oauth/callback', 'pinpop://expo-sharing']);
});

it('real share runtime consumes once only after unlock; changed owner drops the deferred entry', async () => {
  const { startShareEntryRuntime } = await import('../features/share-intent');
  let blocked = true,
    owner = 'owner-A',
    receive!: (event: { url: string }) => void;
  const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
  const controller = {
    captureColdInitial: () => ({}),
    isColdInitialEligible: () => true,
    beginMatchingWarm: () => ({}),
    beginMatchingCold: () => ({}),
    publishOutcome: vi.fn(),
    dispose: vi.fn(),
  } as unknown as import('../features/share-intent').SharePreviewController;
  const consume = vi.fn(
    async () =>
      ({
        kind: 'EMPTY',
      }) as unknown as import('../features/share-intent').ShareIntakeResult,
  );
  const runtime = startShareEntryRuntime({
    enabled: true,
    consume,
    controller,
    linkSource: deferShareLinks(
      {
        addEventListener: (_, fn) => {
          receive = fn;
          return { remove() {} };
        },
        getInitialURL: async () => null,
      },
      queue,
      () => owner,
    ),
  });
  receive({ url: 'pinpop://expo-sharing' });
  receive({ url: 'pinpop://oauth/callback' });
  await Promise.resolve();
  expect(consume).not.toHaveBeenCalled();
  blocked = false;
  queue.flush();
  await Promise.resolve();
  expect(consume).toHaveBeenCalledTimes(1);
  blocked = true;
  receive({ url: 'pinpop://expo-sharing' });
  owner = 'owner-B';
  blocked = false;
  queue.flush();
  expect(consume).toHaveBeenCalledTimes(1);
  runtime.stop();
  queue.clear();
});
it('superseded cold share promises settle without consuming or leaking a pending callback', async () => {
  let receive!: (event: { url: string }) => void;
  const queue = new UpdateEntryDeferral({ blocked: () => true } as UpdatePolicyController);
  const source = deferShareLinks(
    {
      addEventListener: (_, fn) => {
        receive = fn;
        return { remove() {} };
      },
      getInitialURL: async () => 'pinpop://expo-sharing',
    },
    queue,
    () => 'owner',
  );
  source.addEventListener('url', () => {});
  const cold = source.getInitialURL();
  await Promise.resolve();
  receive({ url: 'pinpop://expo-sharing' });
  expect(await cold).toBeNull();
  queue.clear();
});
