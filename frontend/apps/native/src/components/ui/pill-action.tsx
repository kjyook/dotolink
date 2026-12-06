import { Pressable, StyleSheet, type PressableProps } from 'react-native';
import { nativePlaceCandidateTokens } from '@pinpop/design-system/native';
import { Text } from './text';

export function PillAction({
  label,
  size = 'md',
  inverse = false,
  disabled: disabledProp = false,
  translate = true,
  ...props
}: Omit<PressableProps, 'style' | 'children'> & {
  readonly label: string;
  readonly size?: 'md' | 'lg';
  readonly inverse?: boolean;
  /** `false`면 `label`을 콘텐츠로 보고 번역하지 않는다. 기본값 `true`는 UI 문구로 보고 번역한다. */
  readonly translate?: boolean;
}) {
  const disabled = disabledProp === true;
  return (
    <Pressable
      cssInterop={false}
      {...props}
      accessibilityRole="button"
      accessibilityState={{ ...props.accessibilityState, disabled }}
      disabled={disabled}
      style={({ pressed }) => [
        styles.root,
        size === 'lg' && styles.large,
        inverse && styles.inverse,
        disabled && styles.disabled,
        pressed && !disabled && styles.pressed,
      ]}
    >
      <Text style={[styles.label, inverse && styles.inverseLabel]} translate={translate}>{label}</Text>
    </Pressable>
  );
}
const styles = StyleSheet.create({
  root: {
    backgroundColor: nativePlaceCandidateTokens.cta,
    borderRadius: 999,
    minHeight: 52,
    minWidth: 44,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 20,
    paddingVertical: 12,
  },
  large: { minHeight: 56 },
  inverse: {
    backgroundColor: 'white',
    borderColor: nativePlaceCandidateTokens.border,
    borderWidth: 1,
  },
  disabled: { opacity: 0.4 },
  pressed: { opacity: 0.75 },
  label: { color: 'white', fontSize: 16, fontWeight: '700', lineHeight: 24, textAlign: 'center' },
  inverseLabel: { color: nativePlaceCandidateTokens.textPrimary },
});
