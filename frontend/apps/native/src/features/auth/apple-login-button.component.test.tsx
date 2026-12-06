import { expect, it, vi } from 'vitest';
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'pressable',
  StyleSheet: { create: (styles: unknown) => styles },
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
import NativeAppleLoginButton from './apple-login-button';
it('keeps Apple login presses and disabled accessibility guarded', () => {
  const onPress = vi.fn();
  const active = NativeAppleLoginButton({ onPress });
  expect(active.props.accessibilityLabel).toBe('Apple로 계속하기');
  active.props.onPress();
  expect(onPress).toHaveBeenCalledOnce();
  const disabled = NativeAppleLoginButton({ onPress, disabled: true });
  expect(disabled.props.disabled).toBe(true);
  expect(disabled.props.accessibilityState).toEqual({ disabled: true, busy: true });
  disabled.props.onPress();
  expect(onPress).toHaveBeenCalledOnce();
});
