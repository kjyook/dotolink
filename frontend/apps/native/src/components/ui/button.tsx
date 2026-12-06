import { useState, type Ref } from 'react';
import { Pressable, View, type PressableProps, type View as NativeView } from 'react-native';
import type { ButtonSize, ButtonState, ButtonVariant } from '@pinpop/design-system/tokens';

import { createNativeButtonStyle } from './styles';
import { Text } from './text';

export interface ButtonProps extends Omit<PressableProps, 'children' | 'disabled' | 'style'> {
  readonly buttonRef?: Ref<NativeView>;
  readonly disabled?: boolean;
  readonly label: string;
  readonly size?: ButtonSize;
  /** `false`면 `label`을 콘텐츠로 보고 번역하지 않는다. 기본값 `true`는 UI 문구로 보고 번역한다. */
  readonly translate?: boolean;
  readonly variant?: ButtonVariant;
}

function resolveButtonState(disabled: boolean, pressed: boolean): ButtonState {
  if (disabled) {
    return 'disabled';
  }

  return pressed ? 'pressed' : 'default';
}

export function Button({
  accessibilityState,
  buttonRef,
  disabled = false,
  label,
  onPressIn,
  onPressOut,
  size = 'md',
  translate = true,
  variant = 'primary',
  ...props
}: ButtonProps) {
  const [pressed, setPressed] = useState(false);
  const styles = createNativeButtonStyle(variant, size, resolveButtonState(disabled, pressed));

  return (
    <Pressable
      {...props}
      ref={buttonRef}
      accessibilityRole="button"
      accessibilityState={{ ...accessibilityState, disabled }}
      disabled={disabled}
      onPressIn={(event) => {
        setPressed(true);
        onPressIn?.(event);
      }}
      onPressOut={(event) => {
        setPressed(false);
        onPressOut?.(event);
      }}
    >
      <View style={styles.container}>
        {styles.inset == null ? null : <View pointerEvents="none" style={styles.inset} />}
        <Text style={styles.label} textRole="label" translate={translate}>
          {label}
        </Text>
      </View>
    </Pressable>
  );
}
