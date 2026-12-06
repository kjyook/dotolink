import { afterEach, expect, it, vi } from 'vitest';
import { hooks, elements } from './native-sheet-test-support';
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: hooks.useEffect.bind(hooks),
  useRef: hooks.useRef.bind(hooks),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  Modal: 'modal',
  ScrollView: 'scroll',
  Platform: { OS: 'ios' },
  StyleSheet: { create: (v: unknown) => v },
  useWindowDimensions: () => ({ height: 844 }),
  BackHandler: { addEventListener: () => ({ remove() {} }) },
  AccessibilityInfo: { announceForAccessibility: vi.fn() },
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('./map-control-icon', () => ({ MapControlIcon: 'icon' }));
vi.mock('./defer-sheet-focus', () => ({ deferSheetFocus: () => () => undefined }));
import { NativeUserLocationPresentation } from './native-user-location-presentation';
import type { NativeUserLocationSnapshot } from './native-user-location-session';
afterEach(() => hooks.reset());
it('publishes permission coverage while keeping the modal alive and clears it on dismissal/unmount', () => {
  const cover = vi.fn();
  let phase: NativeUserLocationSnapshot['phase'] = 'denied-settings-required';
  const render = () =>
    hooks.render(() =>
      NativeUserLocationPresentation({
        snapshot: {
          phase,
          permission: 'unknown',
          focusRequestId: 0,
          entryEpoch: 1,
          shouldMountUserLocation: false,
          shouldRenderSquirrel: false,
        },
        onDismiss() {},
        onPrimaryAction() {},
        active: true,
        onCoveredChange: cover,
      }),
    );
  let tree = render();
  expect(cover).toHaveBeenLastCalledWith(true);
  expect(elements(tree, (n) => n.type === 'modal')[0]!.props.visible).toBe(true);
  hooks.replayEffects();
  tree = render();
  expect(cover).toHaveBeenLastCalledWith(true);
  expect(elements(tree, (n) => n.type === 'modal')[0]!.props.visible).toBe(true);
  phase = 'service-unavailable';
  tree = render();
  expect(cover).toHaveBeenLastCalledWith(false);
  expect(elements(tree, (n) => n.type === 'modal')[0]!.props.visible).toBe(false);
  hooks.reset();
  expect(cover).toHaveBeenLastCalledWith(false);
});
