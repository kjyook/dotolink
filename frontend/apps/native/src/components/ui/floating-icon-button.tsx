import type { ReactNode, Ref } from 'react';
import { Pressable, StyleSheet, View, type PressableProps } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { DpIcon } from './dp-icon';
import { floatingActionShadow } from './floating-action-shadow';

/** Figma MyRoom icon action: a 48pt cream surface with a centered 24pt icon. */
export function FloatingIconButton({
  children,
  icon,
  ref,
  ...props
}: Omit<PressableProps, 'style' | 'children'> & {
  icon: 'announcement' | 'megaphone' | 'bell' | 'settings';
  children?: ReactNode;
  ref?: Ref<View>;
}) {
  return (
    <Pressable
      {...props}
      // NativeWind otherwise flattens the RN callback and drops the circle and hit area.
      cssInterop={false}
      ref={ref}
      accessibilityRole="button"
      style={({ pressed }) => [styles.button, pressed && styles.pressed]}
    >
      <DpIcon name={icon} />
      {children}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: {
    ...floatingActionShadow,
    width: 48,
    height: 48,
    borderRadius: 24,
    backgroundColor: nativeLightTokens.color.surface,
    alignItems: 'center',
    justifyContent: 'center',
    flexShrink: 0,
  },
  pressed: { opacity: 0.72 },
});
