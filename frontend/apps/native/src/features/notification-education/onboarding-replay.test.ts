import { expect, it, vi } from 'vitest';
vi.mock('react-native', () => ({
  StyleSheet: { create: (value: unknown) => value },
  View: 'View',
}));
vi.mock('../../components/ui', () => ({ Button: 'Button' }));
import { createNotificationEducationReplayStore, createNotificationEducationReplaySession, NotificationEducationReplayButton } from './onboarding-replay';
it('makes a ready replay without resetting or reusing an installation marker', async () => {
  const first = createNotificationEducationReplayStore();
  await first.initialize();
  expect(first.getSnapshot()).toMatchObject({ marker: 'pending', readable: true });
  await first.consume();
  const second = createNotificationEducationReplayStore();
  await second.initialize();
  expect(first.getSnapshot().marker).toBe('consumed');
  expect(second.getSnapshot().marker).toBe('pending');
});

it('keeps the replay entry below the left logo and connected to the real flow action', () => {
  const onPress = vi.fn();
  const buttonRef = { current: null };
  const tree = NotificationEducationReplayButton({ top: 59 + 84, onPress, buttonRef });
  expect(Object.assign({}, ...tree.props.style)).toMatchObject({ left: 20, top: 143 });
  expect(Object.assign({}, ...tree.props.style)).not.toHaveProperty('right');
  expect(tree.props.children.props.buttonRef).toBe(buttonRef);
  expect(tree.props.children.props.label).toBe('안내 다시 보기');
  tree.props.children.props.onPress();
  expect(onPress).toHaveBeenCalledOnce();
});

it('gives an interrupted replay a new presentation lifetime on the next request', async () => {
  const { createNotificationEducationController } = await import('./education-controller');
  const context = { owner: 7, signedOut: false, authenticated: true, sessionReady: true,
    foreground: true, supported: true, mapAvailable: true, reducedMotion: true,
    registration: 'not-determined' as const };
  const make = (store: ReturnType<typeof createNotificationEducationReplayStore>) => {
    const controller = createNotificationEducationController(store, {
      permissions: { readPushPermission: async () => 'not-determined', openSettings: async () => {} },
      enable: () => {}, share: async () => {},
    });
    controller.update(context);
    controller.start();
    return controller;
  };
  const first = createNotificationEducationReplaySession(7);
  await first.store.initialize();
  const oldController = make(first.store);
  oldController.update({ ...context, mapAvailable: false });
  expect(oldController.getSnapshot()).toMatchObject({ visible: false, step: 'share' });
  const next = createNotificationEducationReplaySession(7);
  await next.store.initialize();
  expect(next.key).not.toBe(first.key);
  const nextController = make(next.store);
  expect(nextController.getSnapshot()).toMatchObject({ visible: true, step: 'share' });
  expect(first.store.getSnapshot().marker).toBe('pending');
  expect(next.store.getSnapshot().marker).toBe('pending');
  oldController.stop();
  nextController.stop();
});
