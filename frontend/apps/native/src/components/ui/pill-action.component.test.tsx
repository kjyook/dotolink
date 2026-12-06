import { describe, expect, it, vi } from 'vitest';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { createNativeStyleInteropProbe } from './native-style-interop.test-helper';

vi.mock('react-native', () => ({
  Pressable: 'Pressable',
  StyleSheet: { create: (styles: unknown) => styles },
}));
vi.mock('./text', () => ({ Text: 'Text' }));
import { PillAction } from './pill-action';

describe('Tutorial CTA paint through the installed iOS NativeWind resolver', () => {
  it('forwards disabled accessibility and keeps its disabled paint when pressed', () => {
    const resolve = createNativeStyleInteropProbe();
    const element = PillAction({
      label: '연습',
      disabled: true,
      accessibilityState: { busy: false },
    });
    const native = resolve(element.props, true);
    expect(native.disabled).toBe(true);
    expect(native.accessibilityState).toEqual({ busy: false, disabled: true });
    expect(native.style).toMatchObject({ backgroundColor: c.cta, opacity: 0.4 });
  });

  it.each([false, true])('keeps inverse=%s paint, touch geometry and press behavior', (inverse) => {
    const resolve = createNativeStyleInteropProbe();
    const onPress = vi.fn();
    const element = PillAction({ label: '연습', inverse, onPress });
    const native = resolve(element.props);
    expect(native.style).toMatchObject({
      backgroundColor: inverse ? 'white' : c.cta,
      borderRadius: 999,
      minHeight: 52,
      alignItems: 'center',
      justifyContent: 'center',
    });
    expect(resolve(element.props, true).style).toMatchObject({
      backgroundColor: inverse ? 'white' : c.cta,
      opacity: 0.75,
    });
    native.onPress();
    expect(onPress).toHaveBeenCalledOnce();
  });
});
