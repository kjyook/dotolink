import { expect, it, vi } from 'vitest';
import { UpdateEntryDeferral } from './update-entry-deferral';
import type { UpdatePolicyController } from '../features/app-update';
const session = vi.hoisted(() => ({
  principal: 1,
  binding: 1,
  profile: 'NAVER_V1',
  data: 1,
  interaction: 1,
}));
vi.mock('../features/auth', () => ({
  useNativeAuth: () => ({
    notificationPrincipalEpoch: session.principal,
    principalBindingEpoch: session.binding,
    placeProfile: session.profile,
    currentMyHomePrincipalEpoch: () => session.principal,
    currentPlaceDataEpoch: () => session.data,
    currentPlaceInteractionEpoch: () => session.interaction,
  }),
}));
import { UpdateSessionFenceBinding } from './update-session-fence';
it('OAuth completion advances the session while auth return waits; current identity then owns the deferred route', () => {
  let blocked = true;
  const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
  const binding = { current: () => '' as string };
  const route = vi.fn();
  UpdateSessionFenceBinding({ binding });
  session.principal++;
  session.binding++;
  UpdateSessionFenceBinding({ binding });
  const owner = binding.current();
  queue.route('auth', () => binding.current() === owner, route);
  expect(route).not.toHaveBeenCalled();
  expect(session.principal).toBe(2);
  blocked = false;
  queue.flush();
  expect(route).toHaveBeenCalledOnce();
});
it.each(['principal', 'binding', 'profile', 'data', 'interaction'] as const)(
  'actual session binding drops stale auth and notification after %s changes',
  (field) => {
    let blocked = true;
    const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
    const binding = { current: () => '' as string };
    UpdateSessionFenceBinding({ binding });
    const owner = binding.current();
    const authReturn = vi.fn(),
      oldNotification = vi.fn(),
      newNotification = vi.fn();
    queue.route('auth', () => binding.current() === owner, authReturn);
    queue.route('notification', () => binding.current() === owner, oldNotification);
    queue.route('notification', () => binding.current() === owner, newNotification);
    if (field === 'profile')
      session.profile = session.profile === 'NAVER_V1' ? 'LEGACY_V1' : 'NAVER_V1';
    else session[field]++;
    UpdateSessionFenceBinding({ binding });
    blocked = false;
    queue.flush();
    expect(authReturn).not.toHaveBeenCalled();
    expect(oldNotification).not.toHaveBeenCalled();
    expect(newNotification).not.toHaveBeenCalled();
  },
);
it('latest notification is released exactly once under the same live identity', () => {
  let blocked = true;
  const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
  const binding = { current: () => '' as string };
  UpdateSessionFenceBinding({ binding });
  const owner = binding.current();
  const actions = [vi.fn(), vi.fn()];
  for (const action of actions)
    queue.route('notification', () => binding.current() === owner, action);
  blocked = false;
  queue.flush();
  queue.flush();
  expect(actions[0]).not.toHaveBeenCalled();
  expect(actions[1]).toHaveBeenCalledOnce();
});
