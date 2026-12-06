import { describe, expect, it, vi } from 'vitest';
import { createNativeStyleInteropProbe } from './native-style-interop.test-helper';
vi.mock('react-native', () => ({
  Pressable: 'Pressable',
  View: 'View',
  StyleSheet: { create: (s: unknown) => s },
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
import { FloatingIconButton } from './floating-icon-button';

describe('map and MyRoom floating icon buttons', () => {
  it.each(['announcement', 'megaphone', 'bell', 'settings'] as const)(
    'retains the %s circle and 48pt hit area through iOS NativeWind',
    (icon) => {
      const resolve = createNativeStyleInteropProbe();
      const onPress = vi.fn();
      const button = FloatingIconButton({ icon, onPress });
      expect(resolve(button.props).style).toMatchObject({
        width: 48,
        height: 48,
        borderRadius: 24,
        backgroundColor: '#FFFDF8',
        alignItems: 'center',
        justifyContent: 'center',
      });
      expect(resolve(button.props, true).style.opacity).toBe(0.72);
      resolve(button.props).onPress();
      expect(onPress).toHaveBeenCalledOnce();
    },
  );
});
