import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createNativeStyleInteropProbe } from '../../components/ui/native-style-interop.test-helper';

const hooks = vi.hoisted(() => ({ pressed: false }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: () => [
    hooks.pressed,
    (value: boolean) => {
      hooks.pressed = value;
    },
  ],
}));
vi.mock('react-native', () => ({
  Pressable: 'Pressable',
  View: 'View',
  StyleSheet: { create: (value: unknown) => value },
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
import { HomeAction, homeColors, homeStyles } from './home-ui';
beforeEach(() => {
  hooks.pressed = false;
});
describe('My Page B buttons through the installed iOS NativeWind resolver', () => {
  it('reproduces the disappearing Pressable callback style seen on the iPhone', () => {
    const resolve = createNativeStyleInteropProbe();
    expect(resolve({ style: () => [homeStyles.button] }).style.backgroundColor).toBeUndefined();
  });
  it.each([
    {
      variant: 'primary' as const,
      disabled: false,
      background: homeColors.cta,
      border: homeColors.cta,
      borderWidth: 0,
      foreground: homeColors.onCta,
    },
    {
      variant: 'secondary' as const,
      disabled: false,
      background: homeColors.surface,
      border: homeColors.borderSubtle,
      borderWidth: 1,
      foreground: homeColors.textPrimary,
    },
    {
      variant: 'primary' as const,
      disabled: true,
      background: homeColors.disabledSurface,
      border: homeColors.disabledSurface,
      borderWidth: 0,
      foreground: homeColors.disabledContent,
    },
    {
      variant: 'secondary' as const,
      disabled: true,
      background: homeColors.disabledSurface,
      border: homeColors.disabledSurface,
      borderWidth: 1,
      foreground: homeColors.disabledContent,
    },
  ])(
    'preserves $variant paint, border and label when disabled=$disabled',
    ({ variant, disabled, background, border, borderWidth, foreground }) => {
      const resolve = createNativeStyleInteropProbe();
      const button = HomeAction({ label: '집 꾸미기', variant, disabled });
      const painted = button.props.children;
      expect(resolve(painted.props).style).toMatchObject({
        backgroundColor: background,
        borderColor: border,
        borderWidth,
        minHeight: variant === 'primary' ? 52 : 48,
        borderRadius: 16,
      });
      const label = painted.props.children.filter(Boolean).at(-1);
      expect(resolve(label.props).style.color).toBe(foreground);
      expect(resolve(button.props).accessibilityState.disabled).toBe(disabled);
    },
  );
  it('preserves visible paint and press handlers while toggling press feedback', () => {
    const resolve = createNativeStyleInteropProbe();
    const onPress = vi.fn(),
      onPressIn = vi.fn(),
      onPressOut = vi.fn();
    const props = { label: '상점에서 구매', onPress, onPressIn, onPressOut };
    const button = HomeAction(props);
    resolve(button.props).onPress();
    expect(onPress).toHaveBeenCalledOnce();
    button.props.onPressIn({});
    expect(onPressIn).toHaveBeenCalledOnce();
    expect(resolve(HomeAction(props).props.children.props).style).toMatchObject({
      backgroundColor: '#513321',
    });
    button.props.onPressOut({});
    expect(onPressOut).toHaveBeenCalledOnce();
    expect(resolve(HomeAction(props).props.children.props).style).toMatchObject({
      backgroundColor: homeColors.cta,
    });
  });
});
