import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';
import { NativeUserLocationSprites } from './native-user-location-sprites';
import {
  NATIVE_USER_LOCATION_SQUIRREL_MANIFEST,
  type NativeUserLocationAvatar,
} from './native-user-location-asset';

const defaultId = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId;
const avatar = (id: string): NativeUserLocationAvatar => ({
  id,
  source: { uri: `file:///cache/${id}.webp` },
  width: 512,
  height: 512,
  pixelRatio: 8,
});
const resolve = () => ({ uri: 'bundle://static-portrait', scale: 2 });
const sessions: NativeUserLocationSprites[] = [];
beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  sessions.splice(0).forEach((session) => session.dispose());
  vi.useRealTimers();
});
function setup() {
  const session = new NativeUserLocationSprites(resolve, 1);
  sessions.push(session);
  session.start();
  return session;
}
function ack(
  session: NativeUserLocationSprites,
  imageId: string,
  status: 'ready' | 'failed' = 'ready',
) {
  const entry = session.snapshot().find((value) => value.imageId === imageId)!;
  entry.gate.onNativeRegistration({
    registrationId: entry.registrationId,
    requestedImageCount: 1,
    status,
  });
}
it('keeps the default visible until a distinct equipped bitmap is ready, and reuses a registered appearance', () => {
  const session = setup();
  session.select(null, 'owner-A');
  expect(session.visible(null, 'owner-A')).toBeNull();
  ack(session, defaultId);
  expect(session.visible(null, 'owner-A')).toBe(defaultId);
  const outfit = avatar('avatar.chestnut.cloud-bunny');
  session.select(outfit, 'owner-A');
  expect(session.visible(outfit, 'owner-A')).toBe(defaultId);
  const custom = session.snapshot()[1]!;
  expect(custom.imageId).not.toBe(defaultId);
  expect(Object.keys(custom.images)).toEqual([custom.imageId]);
  ack(session, custom.imageId);
  expect(session.visible(outfit, 'owner-A')).toBe(custom.imageId);
  session.select(undefined, 'owner-A');
  session.select({ ...outfit }, 'owner-A');
  expect(session.snapshot()).toHaveLength(2);
  expect(session.visible(outfit, 'owner-A')).toBe(custom.imageId);
});
it.each(['failure', 'timeout'] as const)(
  'retains the visible bitmap through a subsequent %s',
  (mode) => {
    const session = setup();
    ack(session, defaultId);
    const first = avatar('avatar.chestnut.none');
    session.select(first, 'A');
    ack(session, session.snapshot()[1]!.imageId);
    const previous = session.visible(first, 'A');
    const next = avatar('avatar.blueberry.none');
    session.select(next, 'A');
    if (mode === 'failure') ack(session, session.snapshot()[2]!.imageId, 'failed');
    else vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
    expect(session.visible(next, 'A')).toBe(previous);
    expect(session.snapshot()[2]!.phase).toBe('failed');
    ack(session, session.snapshot()[2]!.imageId); // Late ACK cannot revive a timed-out attempt.
    expect(session.snapshot()[2]!.phase).toBe('failed');
  },
);
it('does not retain the prior account appearance during logout, successor loading, or late completion', () => {
  const session = setup();
  ack(session, defaultId);
  const a = avatar('avatar.chestnut.none');
  session.select(a, 'A');
  ack(session, session.snapshot()[1]!.imageId);
  const b = avatar('avatar.blueberry.none');
  expect(session.visible(b, 'B')).toBe(defaultId); // Fence applies even before the React effect.
  expect(session.visible(null, 'B')).toBe(defaultId);
  expect(session.visible(undefined, 'A')).toBe(defaultId);
  session.select(b, 'B');
  ack(session, session.snapshot()[1]!.imageId);
  expect(session.visible(b, 'B')).toBe(defaultId);
  ack(session, session.snapshot()[2]!.imageId);
  expect(session.visible(b, 'B')).toBe(session.snapshot()[2]!.imageId);
});
it('allows a ready outfit when default decode fails and cancels bounds on disposal', () => {
  const session = setup();
  const outfit = avatar('avatar.acorn.none');
  session.select(outfit, 'A');
  ack(session, defaultId, 'failed');
  ack(session, session.snapshot()[1]!.imageId);
  expect(session.visible(outfit, 'A')).toBe(session.snapshot()[1]!.imageId);
  const listener = vi.fn();
  session.subscribe(listener);
  session.select(avatar('avatar.blueberry.none'), 'A');
  listener.mockClear();
  session.dispose();
  vi.advanceTimersByTime(60_000);
  expect(listener).not.toHaveBeenCalled();
});
